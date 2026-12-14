package com.haebi.fitpartner.runtime

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.json.JSONArray
import java.io.ByteArrayOutputStream
import java.net.URI
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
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
    BILLING_REFRESH("POST","/v1/billing/refresh"),
    MEDIA_CONSENT("POST","/v1/media/consent"),
    MEDIA_UPLOAD("POST","/v1/media/upload"),
    MEDIA_LIST("POST","/v1/media/list"),
    MEDIA_READ("POST","/v1/media/read"),
    MEDIA_REMOVE("POST","/v1/media/remove"),
    MEDIA_MEMO("POST","/v1/media/memo"),
    MEAL_PHOTO("POST","/v1/ai/meal-photo"),
    COMMUNITY_CONSENT("POST","/v1/community-media/consent"),
    COMMUNITY_SUBMIT("POST","/v1/community-media/submit"),
    COMMUNITY_FEED("POST","/v1/community-media/feed"),
    COMMUNITY_MINE("POST","/v1/community-media/mine"),
    COMMUNITY_READ("POST","/v1/community-media/read"),
    COMMUNITY_WITHDRAW("POST","/v1/community-media/withdraw"),
    COMMUNITY_REPORT("POST","/v1/community-media/report"),
    COMMUNITY_BLOCK("POST","/v1/community-media/block"),
    COMMUNITY_BLOCKED("POST","/v1/community-media/blocked"),
    COMMUNITY_UNBLOCK("POST","/v1/community-media/unblock"),
    COMMUNITY_REACT("POST","/v1/community-media/react"),
    COMMUNITY_ROLE("POST","/v1/community-media/role"),
    COMMUNITY_QUEUE("POST","/v1/community-media/queue"),
    COMMUNITY_REVIEW_READ("POST","/v1/community-media/review-read"),
    COMMUNITY_REVIEW("POST","/v1/community-media/review"),
    PRIVACY_STATUS("POST","/v1/privacy/status"),
    PRIVACY_REQUEST("POST","/v1/privacy/request"),
    PRIVACY_ADVANCE("POST","/v1/privacy/advance"),
    RECORDS_STATUS("POST","/v1/records/status"),
    RECORDS_CONSENT("POST","/v1/records/consent"),
    RECORDS_READ("POST","/v1/records/read"),
    RECORDS_WRITE("POST","/v1/records/write"),
    RECORDS_ERASE("POST","/v1/records/erase"),
    RECORDS_V2_MANIFEST("POST","/v1/records/v2/manifest"),
    RECORDS_V2_PAGE("POST","/v1/records/v2/page"),
    RECORDS_V2_BEGIN("POST","/v1/records/v2/begin"),
    RECORDS_V2_STAGE("POST","/v1/records/v2/stage"),
    RECORDS_V2_COMMIT("POST","/v1/records/v2/commit"),
    RECORDS_V2_DISCARD("POST","/v1/records/v2/discard"),
    CHALLENGE_WEEK("POST","/v1/challenge/week"),
    CHALLENGE_CONSENT("POST","/v1/challenge/consent"),
    CHALLENGE_START("POST","/v1/challenge/start"),
    CHALLENGE_EVENT("POST","/v1/challenge/event"),
    COMMUNITY_SUBMIT_SUMMARY("POST","/v1/community-media/submit-summary")
}

class RuntimeRequestException(val status:Int):Exception("Server request unavailable ($status)")
class RuntimeNetworkUnavailable:java.io.IOException("Network unavailable")

interface RuntimeTransport {
    suspend fun call(uid:String,route:RuntimeRoute,body:JSONObject?=null):JSONObject
}

private const val MEDIA_JSON_LIMIT=((8*1024*1024+2)/3)*4+8192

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
        val result=try{withContext(Dispatchers.IO) {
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
                    // Larger JSON is restricted to the authenticated, bounded image upload route.
                    val limit=when(route){RuntimeRoute.MEDIA_UPLOAD->MEDIA_JSON_LIMIT;RuntimeRoute.RECORDS_WRITE,RuntimeRoute.RECORDS_V2_STAGE->com.haebi.fitpartner.records.SYNC_HTTP_LIMIT;else->64*1024}
                    require(bytes.size<=limit)
                    connection.doOutput=true
                    connection.setRequestProperty("Content-Type","application/json; charset=utf-8")
                    connection.setFixedLengthStreamingMode(bytes.size)
                    try{connection.outputStream.use{it.write(bytes)}}finally{bytes.fill(0)}
                }
                val status=connection.responseCode
                if(status!=200)throw RuntimeRequestException(status)
                check(connection.contentType?.substringBefore(";")?.trim()=="application/json")
                val output=ByteArrayOutputStream()
                connection.inputStream.use { input ->
                    val buffer=ByteArray(8192)
                    while(true){
                        val count=input.read(buffer);if(count<0)break
                        val limit=if(route in setOf(RuntimeRoute.MEDIA_READ,RuntimeRoute.COMMUNITY_READ,RuntimeRoute.COMMUNITY_REVIEW_READ))MEDIA_JSON_LIMIT else 512*1024
                        check(count>0 && output.size()+count<=limit)
                        output.write(buffer,0,count)
                    }
                }
                val raw=output.toString(Charsets.UTF_8.name())
                if(route==RuntimeRoute.MEDIA_LIST)JSONObject().put("photos",JSONArray(raw))else JSONObject(raw)
            }finally{connection.disconnect()}
        }
        }catch(_:UnknownHostException){throw RuntimeNetworkUnavailable()}
        catch(_:SocketTimeoutException){throw RuntimeNetworkUnavailable()}
        catch(_:SocketException){throw RuntimeNetworkUnavailable()}
        if(currentUid()!=uid)throw RuntimeRequestException(401)
        return result
    }
}
