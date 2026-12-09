package com.haebi.fitpartner.photos

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.util.AtomicFile
import android.util.Base64
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.security.MessageDigest
import java.time.LocalDate
import java.util.UUID

/** Synthetic development identities only. Never infer owner from an image or a user-provided path. */
internal data class PhotoAccess(val owner:String,val adult:Boolean,val photoConsent:Boolean){
    init{require(owner.matches(Regex("fixture-[a-zA-Z0-9_-]{1,100}")))}
}
internal data class PrivatePhoto(val id:String,val date:LocalDate,val memo:String,val revision:Long,val width:Int,val height:Int)
internal data class PhotoCopy(val record:PrivatePhoto,val png:ByteArray)

private const val MAX_INPUT=8*1024*1024
private const val MAX_PNG=8*1024*1024
private const val MAX_RECORD=12*1024*1024
private const val MAX_DIM=1600

private fun readBounded(input:InputStream,limit:Int):ByteArray{
    val output=ByteArrayOutputStream()
    val buffer=ByteArray(8192)
    var total=0
    while(true){
        val n=input.read(buffer)
        if(n<0)break
        if(n==0){val b=input.read();if(b<0)break;total++;require(total<=limit);output.write(b)}
        else{total+=n;require(total<=limit){"File exceeds size limit"};output.write(buffer,0,n)}
    }
    return output.toByteArray()
}

private fun digest(bytes:ByteArray):String=MessageDigest.getInstance("SHA-256").digest(bytes).joinToString(""){"%02x".format(it.toInt() and 255)}

/** Copy decoded pixels, not source file metadata. Bound encoded size, dimensions and allocation. */
internal object PhotoSanitizer{
    data class Sanitized(val png:ByteArray,val width:Int,val height:Int)
    fun sanitize(source:InputStream):Sanitized{
        val bytes=readBounded(source,MAX_INPUT)
        require(bytes.isNotEmpty())
        val bounds=BitmapFactory.Options().apply{inJustDecodeBounds=true}
        BitmapFactory.decodeByteArray(bytes,0,bytes.size,bounds)
        require(bounds.outMimeType in setOf("image/jpeg","image/png")){"Only JPEG/PNG is accepted"}
        require(bounds.outWidth in 1..8192&&bounds.outHeight in 1..8192&&bounds.outWidth.toLong()*bounds.outHeight<=16_000_000L){"Invalid image dimensions"}
        var sample=1
        while(maxOf(bounds.outWidth,bounds.outHeight)/sample>MAX_DIM*2)sample*=2
        val orientation=runCatching{ExifInterface(ByteArrayInputStream(bytes)).getAttributeInt(ExifInterface.TAG_ORIENTATION,ExifInterface.ORIENTATION_NORMAL)}.getOrDefault(ExifInterface.ORIENTATION_NORMAL)
        val decoded=requireNotNull(BitmapFactory.decodeByteArray(bytes,0,bytes.size,BitmapFactory.Options().apply{
            inSampleSize=sample;inPreferredConfig=Bitmap.Config.ARGB_8888
        }))
        var oriented:Bitmap=decoded
        var scaled:Bitmap=decoded
        try{
            val matrix=Matrix()
            when(orientation){
                ExifInterface.ORIENTATION_FLIP_HORIZONTAL->matrix.setScale(-1f,1f)
                ExifInterface.ORIENTATION_ROTATE_180->matrix.setRotate(180f)
                ExifInterface.ORIENTATION_FLIP_VERTICAL->matrix.setScale(1f,-1f)
                ExifInterface.ORIENTATION_TRANSPOSE->{matrix.setRotate(90f);matrix.postScale(-1f,1f)}
                ExifInterface.ORIENTATION_ROTATE_90->matrix.setRotate(90f)
                ExifInterface.ORIENTATION_TRANSVERSE->{matrix.setRotate(-90f);matrix.postScale(-1f,1f)}
                ExifInterface.ORIENTATION_ROTATE_270->matrix.setRotate(-90f)
            }
            if(!matrix.isIdentity)oriented=Bitmap.createBitmap(decoded,0,0,decoded.width,decoded.height,matrix,true)
            val factor=minOf(1.0,MAX_DIM.toDouble()/maxOf(oriented.width,oriented.height))
            scaled=if(factor==1.0)oriented else Bitmap.createScaledBitmap(oriented,maxOf(1,(oriented.width*factor).toInt()),maxOf(1,(oriented.height*factor).toInt()),true)
            val output=ByteArrayOutputStream()
            check(scaled.compress(Bitmap.CompressFormat.PNG,100,output))
            val png=output.toByteArray()
            require(png.size<=MAX_PNG){"Sanitized copy exceeds limit"}
            return Sanitized(png,scaled.width,scaled.height)
        }finally{
            if(scaled!==oriented&&scaled!==decoded)scaled.recycle()
            if(oriented!==decoded)oriented.recycle()
            decoded.recycle()
        }
    }
}

/** Debug-only private local copies. No external storage, URLs, public visibility or cloud transfer. */
internal class PrivatePhotoStore(context:Context,namespace:String="fp-demo-photos-v1"){
    init{require(namespace.matches(Regex("fp-demo-[a-zA-Z0-9_-]{1,100}")))}
    private val root=File(context.applicationContext.noBackupFilesDir,namespace)
    private fun verify(a:PhotoAccess){check(a.adult&&a.photoConsent){"Photo consent required"}}
    private fun folder(a:PhotoAccess)=File(root,digest(a.owner.toByteArray(Charsets.UTF_8)))
    private fun file(a:PhotoAccess,id:String):File{
        require(id.matches(Regex("[a-f0-9-]{36}")))
        return File(folder(a),"$id.json")
    }
    private fun names(a:PhotoAccess)=folder(a).listFiles().orEmpty().filter{it.isFile&&it.name.matches(Regex("[a-f0-9-]{36}[.]json"))}
    private fun read(a:PhotoAccess,id:String):PhotoCopy?{
        val base=file(a,id)
        val atomic=AtomicFile(base)
        val raw=try{atomic.openRead().use{readBounded(it,MAX_RECORD)}}catch(_:java.io.FileNotFoundException){return null}
        val j=JSONObject(raw.toString(Charsets.UTF_8))
        check(j.getInt("schema")==1&&j.getString("id")==id&&j.getString("owner")==digest(a.owner.toByteArray(Charsets.UTF_8)))
        val png=Base64.decode(j.getString("png"),Base64.NO_WRAP)
        check(png.size<=MAX_PNG&&digest(png)==j.getString("sha256"))
        val record=PrivatePhoto(id,LocalDate.parse(j.getString("date")),j.getString("memo"),j.getLong("revision"),j.getInt("width"),j.getInt("height"))
        check(record.revision>=1&&record.width in 1..MAX_DIM&&record.height in 1..MAX_DIM)
        return PhotoCopy(record,png)
    }
    private fun write(a:PhotoAccess,copy:PhotoCopy){
        val base=file(a,copy.record.id)
        check(base.parentFile!!.isDirectory||base.parentFile!!.mkdirs())
        val r=copy.record
        val bytes=JSONObject().put("schema",1).put("owner",digest(a.owner.toByteArray(Charsets.UTF_8)))
            .put("id",r.id).put("date",r.date.toString()).put("memo",r.memo).put("revision",r.revision)
            .put("width",r.width).put("height",r.height).put("sha256",digest(copy.png))
            .put("png",Base64.encodeToString(copy.png,Base64.NO_WRAP)).toString().toByteArray(Charsets.UTF_8)
        require(bytes.size<=MAX_RECORD)
        val atomic=AtomicFile(base);val output=atomic.startWrite()
        try{output.write(bytes);atomic.finishWrite(output)}catch(e:Exception){atomic.failWrite(output);throw e}
    }
    private fun validMemo(memo:String){require(memo.length<=200&&!memo.any{it.isISOControl()})}
    fun add(a:PhotoAccess,date:LocalDate,memo:String,source:InputStream):PrivatePhoto{
        verify(a);validMemo(memo)
        val clean=PhotoSanitizer.sanitize(source)
        return synchronized(lock){
            check(names(a).size<100){"Fixture album capacity reached"}
            val id=UUID.randomUUID().toString()
            check(read(a,id)==null)
            val record=PrivatePhoto(id,date,memo,1,clean.width,clean.height)
            write(a,PhotoCopy(record,clean.png));record
        }
    }
    fun list(a:PhotoAccess):List<PrivatePhoto> = synchronized(lock){
        verify(a)
        names(a).mapNotNull{read(a,it.nameWithoutExtension)?.record}.sortedWith(compareByDescending<PrivatePhoto>{it.date}.thenBy{it.id})
    }
    fun get(a:PhotoAccess,id:String):PhotoCopy?=synchronized(lock){verify(a);read(a,id)}
    fun editMemo(a:PhotoAccess,id:String,revision:Long,memo:String):PrivatePhoto=synchronized(lock){
        verify(a);validMemo(memo)
        val old=requireNotNull(read(a,id));check(old.record.revision==revision&&revision<Long.MAX_VALUE)
        val next=old.record.copy(memo=memo,revision=revision+1)
        write(a,old.copy(record=next));next
    }
    /** Authenticated owner deletion remains possible after photo consent withdrawal. */
    fun delete(a:PhotoAccess,id:String,revision:Long):Boolean=synchronized(lock){
        val old=read(a,id)?:return@synchronized false
        if(old.record.revision!=revision)return@synchronized false
        AtomicFile(file(a,id)).delete()
        read(a,id)==null
    }
    private companion object{val lock=Any()}
}
