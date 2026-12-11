package com.haebi.fitpartner.runtime

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.URI
import javax.net.ssl.HttpsURLConnection

/** Only short-lived Firebase ID and App Check credentials. Never saved by this client or logged. */
class RuntimeCredentials(val uid:String, val idToken:String, val appCheckToken:String) {
    override fun toString() = "RuntimeCredentials(redacted)"
}

enum class RuntimeRoute(val method:String,val path:String) {
    PROFILE_GET("GET","/v1/profile"),
    PROFILE_SAVE("POST","/v1/profile"),
    ACCOUNT_STATUS("GET","/v1/account/status"),
    PLAN_CURRENT("GET","/v1/plans/current"),
    PLAN_GENERATE("POST","/v1/ai/plan"),
    MEAL_TEXT("POST","/v1/ai/meal-text"),
    LOCAL_REPORT("POST","/v1/ai/local-report"),
    BILLING_CONFIG("GET","/v1/billing/config"),
    BILLING_REFRESH("POST","/v1/billing/refresh")
}

class RuntimeRequestException(val status:Int):Exception("Server request unavailable ($status)")

interface RuntimeTransport {
    suspend fun call(uid:String,route:RuntimeRoute,body:JSONObject?=null):JSONObject
}

/** Configured origin is build-time only, never from a user-provided URL or remote response. */
object RuntimeEndpoint {
    fun origin(value:String):URI {
        val uri=URI(value)
        require(uri.scheme=="https" && uri.host?.matches(Regex("[A-Za-z0-9-]+(?:[.][A-Za-z0-9-]+)+"))==true &&
            uri.host.any(Char::isLetter) && !uri.host.endsWith(".invalid") && uri.userInfo==null && uri.port in setOf(-1,443) &&
            uri.rawQuery==null && uri.rawFragment==null && uri.path in setOf("","/"))
        return uri
    }
}

class RuntimeHttpsClient(
    origin:String,
    private val credentials:suspend(String)->RuntimeCredentials?,
    private val currentUid:()->String?
):RuntimeTransport {
    private val base=RuntimeEndpoint.origin(origin)
    override suspend fun call(uid:String,route:RuntimeRoute,body:JSONObject?):JSONObject {
        require(uid.isNotBlank() && currentUid()==uid)
        require((route.method=="GET" && body==null)||(route.method=="POST" && body!=null))
        val token=credentials(uid)?:throw RuntimeRequestException(401)
        require(token.uid==uid && currentUid()==uid)
        require(listOf(token.idToken,token.appCheckToken).all { it.length in 1..8192 && it.none(Char::isWhitespace) && it.none(Char::isISOControl) })
        val result=withContext(Dispatchers.IO) {
            val connection=base.resolve(route.path).toURL().openConnection() as HttpsURLConnection
            try {
                connection.instanceFollowRedirects = false
                connection.useCaches=false
                connection.connectTimeout=10_000
                connection.readTimeout=30_000
                connection.requestMethod=route.method
                connection.setRequestProperty("Accept","application/json")
                connection.setRequestProperty("Cache-Control","no-store")
                connection.setRequestProperty("Authorization","Bearer "+token.idToken)
                connection.setRequestProperty("X-Firebase-AppCheck",token.appCheckToken)
                if(body!=null){
                    val bytes=body.toString().toByteArray(Charsets.UTF_8)
                    require(bytes.size<=64*1024)
                    connection.doOutput=true
                    connection.setRequestProperty("Content-Type","application/json; charset=utf-8")
                    connection.setFixedLengthStreamingMode(bytes.size)
                    connection.outputStream.use{it.write(bytes)}
                }
                val status=connection.responseCode
                if(status!=200)throw RuntimeRequestException(status)
                check(connection.contentType?.substringBefore(";")?.trim()=="application/json")
                val output=ByteArrayOutputStream()
                connection.inputStream.use { input ->
                    val buffer=ByteArray(8192)
                    while(true){
                        val count=input.read(buffer);if(count<0)break
                        check(count>0 && output.size()+count<=512*1024)
                        output.write(buffer,0,count)
                    }
                }
                JSONObject(output.toString(Charsets.UTF_8.name()))
            }finally{connection.disconnect()}
        }
        if(currentUid()!=uid)throw RuntimeRequestException(401)
        return result
    }
}
