package com.haebi.fitpartner.photos

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import com.haebi.fitpartner.runtime.RuntimeRoute
import com.haebi.fitpartner.runtime.RuntimeTransport
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.time.LocalDate

internal enum class PhotoPurpose(val wire:String){PROGRESS("progress"),MEAL("meal")}
internal data class RemotePhoto(val id:String,val purpose:PhotoPurpose,val date:LocalDate,val revision:Long,
    val width:Int,val height:Int,val state:String,val memo:String="",val memoRevision:Long=1){
    init{
        require(id.matches(Regex("[a-f0-9]{64}"))&&revision in 1..1_000_000_000_000L)
        require(width in 1..1600&&height in 1..1600&&state in setOf("staging","ready","deleting"))
        require(validPhotoMemo(memo)&&memoRevision in 1..1_000_000_000_000L)
    }
    override fun toString()="RemotePhoto(redacted)"
}
internal fun validPhotoMemo(value:String)=value.length<=200&&value.none{it.isISOControl()}
internal fun samePhotoImage(a:RemotePhoto,b:RemotePhoto)=a.copy(memo="",memoRevision=1)==b.copy(memo="",memoRevision=1)
internal class PhotoUploadResult(val photo:RemotePhoto?,val requiresCleanup:Boolean)
internal class PhotoDeletion(val revision:Long,val deleted:Boolean)
internal class PhotoConsentResult(val revision:Long,val accepted:Boolean)

class RuntimePhotoClient(private val transport:RuntimeTransport){
    private fun JSONObject.text(name:String)=get(name) as? String?:error("Invalid photo field")
    private fun JSONObject.integral(name:String):Long=when(val v=get(name)){
        is Int->v.toLong()
        is Long->v
        else->error("Invalid photo number")
    }
    private fun JSONObject.dimension(name:String)=integral(name).also{require(it in 1..1600)}.toInt()
    private fun JSONObject.flag(name:String)=get(name) as? Boolean?:error("Invalid photo flag")
    private fun JSONObject.keysAre(vararg names:String)=require(keys().asSequence().toSet()==names.toSet())
    private val photoKeys=setOf("id","purpose","date","revision","width","height","state")
    private fun id(value:String)=value.also{require(it.matches(Regex("[a-f0-9]{64}")))}
    private fun parsePhoto(j:JSONObject,extra:Set<String> = emptySet()):RemotePhoto{
        val keys=j.keys().asSequence().toSet()
        val expected=photoKeys+extra
        require(keys in setOf(expected,expected+"memo",expected+setOf("memo","memoRevision")))
        val date=LocalDate.parse(j.text("date"));require(date.toString()==j.text("date"))
        return RemotePhoto(id(j.text("id")),PhotoPurpose.entries.single{it.wire==j.text("purpose")},date,j.integral("revision"),
            j.dimension("width"),j.dimension("height"),j.text("state"),if(j.has("memo"))j.text("memo")else "",
            if(j.has("memoRevision"))j.integral("memoRevision")else 1)
    }
    internal suspend fun consent(uid:String,revision:Long,accepted:Boolean):PhotoConsentResult{
        require(revision in 1 until 1_000_000_000_000L)
        val j=transport.call(uid,RuntimeRoute.MEDIA_CONSENT,JSONObject().put("version","v1").put("accepted",accepted).put("expectedRevision",revision))
        j.keysAre("revision","photoConsent")
        require(j.integral("revision")==revision+1&&j.flag("photoConsent")==accepted)
        return PhotoConsentResult(revision+1,accepted)
    }
    internal suspend fun list(uid:String):List<RemotePhoto>{
        val j=transport.call(uid,RuntimeRoute.MEDIA_LIST,JSONObject());j.keysAre("photos")
        val rows=j.getJSONArray("photos");require(rows.length()<=100)
        return (0 until rows.length()).map{parsePhoto(rows.getJSONObject(it))}.also{require(it.map(RemotePhoto::id).distinct().size==it.size)}
    }
    internal suspend fun upload(uid:String,key:String,date:LocalDate,purpose:PhotoPurpose,memo:String,clean:PhotoSanitizer.Sanitized):PhotoUploadResult{
        require(key.matches(Regex("[A-Za-z0-9_-]{12,80}"))&&validPhotoMemo(memo))
        require(clean.png.size in 45..MAX_PRIVATE_PNG&&clean.width in 1..1600&&clean.height in 1..1600)
        val j=transport.call(uid,RuntimeRoute.MEDIA_UPLOAD,JSONObject().put("requestKey",key).put("date",date.toString())
            .put("purpose",purpose.wire).put("memo",memo).put("storageConsent",true)
            .put("imageBase64",Base64.encodeToString(clean.png,Base64.NO_WRAP)))
        if(j.opt("requiresCleanup")==true){
            j.keysAre("id","state","requiresCleanup");id(j.text("id"));require(j.text("state")=="deleting")
            return PhotoUploadResult(null,true)
        }
        val replay=j.flag("replay")
        val photo=parsePhoto(j,setOf("replay"))
        require(photo.state=="ready"&&photo.purpose==purpose&&photo.date==date&&(replay||photo.memo==memo)&&photo.width==clean.width&&photo.height==clean.height)
        return PhotoUploadResult(photo,false)
    }
    internal suspend fun editMemo(uid:String,expected:RemotePhoto,memo:String):RemotePhoto{
        require(expected.state=="ready"&&validPhotoMemo(memo))
        val next=parsePhoto(transport.call(uid,RuntimeRoute.MEDIA_MEMO,JSONObject()
            .put("photoId",expected.id).put("expectedRevision",expected.revision)
            .put("expectedMemoRevision",expected.memoRevision).put("memo",memo)))
        require(samePhotoImage(next,expected)&&next.memo==memo&&next.memoRevision==expected.memoRevision+
            (if(memo==expected.memo)0L else 1L))
        return next
    }
    /** Fresh authenticated read; the caller owns and must clear the returned bytes. */
    internal suspend fun readPng(uid:String,expected:RemotePhoto):ByteArray{
        require(expected.state=="ready")
        val j=transport.call(uid,RuntimeRoute.MEDIA_READ,JSONObject().put("photoId",expected.id))
        val actual=parsePhoto(j,setOf("imageBase64"))
        require(actual==expected)
        return withContext(Dispatchers.IO){
            val encoded=j.text("imageBase64")
            require(encoded.length in 1..((MAX_PRIVATE_PNG+2)/3)*4&&encoded.length%4==0)
            val bytes=Base64.decode(encoded,Base64.NO_WRAP)
            try{
                require(bytes.size in 45..MAX_PRIVATE_PNG&&Base64.encodeToString(bytes,Base64.NO_WRAP)==encoded)
                require(bytes.copyOfRange(0,8).contentEquals(byteArrayOf(137.toByte(),80,78,71,13,10,26,10)))
                val bounds=BitmapFactory.Options().apply{inJustDecodeBounds=true}
                BitmapFactory.decodeByteArray(bytes,0,bytes.size,bounds)
                require(bounds.outMimeType=="image/png"&&bounds.outWidth==actual.width&&bounds.outHeight==actual.height)
                bytes
            }catch(e:Throwable){bytes.fill(0);throw e}
        }
    }
    internal suspend fun read(uid:String,expected:RemotePhoto):Bitmap{
        val bytes=readPng(uid,expected)
        return try{withContext(Dispatchers.IO){requireNotNull(BitmapFactory.decodeByteArray(bytes,0,bytes.size))}}
        finally{bytes.fill(0)}
    }
    internal suspend fun remove(uid:String,photo:RemotePhoto):PhotoDeletion{
        val j=transport.call(uid,RuntimeRoute.MEDIA_REMOVE,JSONObject().put("photoId",photo.id).put("expectedRevision",photo.revision))
        val state=j.text("state");require(j.text("id")==photo.id)
        val revision=j.integral("revision");require(revision in photo.revision..1_000_000_000_000L)
        if(state=="deleted")j.keysAre("id","state","revision")
        else{require(state=="deleting"&&j.flag("requiresCleanup"));j.keysAre("id","state","revision","requiresCleanup")}
        return PhotoDeletion(revision,state=="deleted")
    }
}
