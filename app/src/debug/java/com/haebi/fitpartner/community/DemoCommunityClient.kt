package com.haebi.fitpartner.community

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL

/** Debug emulator endpoint only. No redirects, persistent token, logging or external server selection. */
internal interface CommunityApi{
    suspend fun call(action:String,body:JSONObject=JSONObject()):Any
}
internal class DemoCommunityClient(private val tokenProvider:suspend ()->String?):CommunityApi{
    private val actions=setOf("enroll","feed","own","submit","react","report","block","blocked","unblock","withdraw","attendance")
    override suspend fun call(action:String,body:JSONObject):Any{
        require(action in actions)
        val token=tokenProvider()?.takeIf{it.length in 1..8192&&it.none(Char::isWhitespace)}?:throw IllegalStateException("Test authentication required")
        return withContext(Dispatchers.IO){
            val connection=URL("http://10.0.2.2:8787/v1/community/$action").openConnection() as HttpURLConnection
            try{
                connection.requestMethod="POST";connection.connectTimeout=5000;connection.readTimeout=10000
                connection.instanceFollowRedirects=false;connection.doOutput=true
                connection.setRequestProperty("Content-Type","application/json")
                connection.setRequestProperty("X-FP-Demo","1")
                connection.setRequestProperty("Authorization","Bearer $token")
                connection.setRequestProperty("Cache-Control","no-store")
                val input=body.toString().toByteArray(Charsets.UTF_8)
                require(input.size<=16384)
                connection.setFixedLengthStreamingMode(input.size)
                connection.outputStream.use{it.write(input)}
                if(connection.responseCode!=200)throw IllegalStateException("Community request unavailable")
                val output=ByteArrayOutputStream()
                connection.inputStream.use{stream->
                    val buf=ByteArray(8192)
                    while(true){
                        val n=stream.read(buf);if(n<0)break
                        check(n>0&&output.size()+n<=262144)
                        output.write(buf,0,n)
                    }
                }
                val text=output.toString(Charsets.UTF_8.name())
                if(text.trimStart().startsWith("["))JSONArray(text) else JSONObject(text)
            }finally{connection.disconnect()}
        }
    }
}
