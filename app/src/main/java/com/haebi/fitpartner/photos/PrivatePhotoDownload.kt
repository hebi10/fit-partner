package com.haebi.fitpartner.photos

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.nio.ByteBuffer
import java.util.UUID
import java.util.zip.CRC32

/** Export only the server-sanitized PNG contract, with no metadata chunks or trailing bytes. */
internal fun validateDownloadPng(bytes:ByteArray,width:Int,height:Int){
    require(bytes.size in 45..MAX_PRIVATE_PNG&&width in 1..1600&&height in 1..1600)
    require(bytes.copyOfRange(0,8).contentEquals(byteArrayOf(137.toByte(),80,78,71,13,10,26,10)))
    val buffer=ByteBuffer.wrap(bytes)
    var offset=8;var header=false;var data=false;var end=false;var count=0
    while(offset<bytes.size){
        require(++count<=2048&&offset<=bytes.size-12)
        val length=buffer.getInt(offset)
        require(length>=0&&length<=bytes.size-offset-12)
        val next=offset+length+12
        val kind=String(bytes,offset+4,4,Charsets.US_ASCII)
        val crc=CRC32().apply{update(bytes,offset+4,length+4)}.value
        require(crc==(buffer.getInt(next-4).toLong() and 0xffffffffL))
        when(kind){
            "IHDR"->{
                require(!header&&offset==8&&length==13&&buffer.getInt(offset+8)==width&&buffer.getInt(offset+12)==height)
                require(bytes[offset+16].toInt()==8&&bytes[offset+17].toInt() in setOf(2,6)&&
                    bytes[offset+18].toInt()==0&&bytes[offset+19].toInt()==0&&bytes[offset+20].toInt()==0)
                header=true
            }
            "IDAT"->{require(header&&!end&&length>0);data=true}
            "IEND"->{require(header&&data&&!end&&length==0&&next==bytes.size);end=true}
            else->error("Unexpected PNG metadata")
        }
        offset=next
    }
    require(header&&data&&end)
}

/** Android 10+ scoped MediaStore. No broad storage permission, public URL or plaintext app cache. */
internal class PrivatePhotoDownload(context:Context){
    private val resolver=context.applicationContext.contentResolver
    suspend fun save(photo:RemotePhoto,bytes:ByteArray,authorized:()->Boolean):Uri=withContext(Dispatchers.IO){
        require(photo.state=="ready")
        validateDownloadPng(bytes,photo.width,photo.height)
        val coroutine=currentCoroutineContext()
        fun checkAccess(){coroutine.ensureActive();check(authorized()){"Photo access changed"}}
        checkAccess()
        val values=ContentValues().apply{
            put(MediaStore.Images.Media.DISPLAY_NAME,"FitPartner_"+UUID.randomUUID().toString()+".png")
            put(MediaStore.Images.Media.MIME_TYPE,"image/png")
            put(MediaStore.Images.Media.RELATIVE_PATH,Environment.DIRECTORY_PICTURES+"/FitPartner")
            put(MediaStore.Images.Media.IS_PENDING,1)
        }
        val uri=requireNotNull(resolver.insert(MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),values))
        var published=false
        try{
            checkAccess()
            requireNotNull(resolver.openOutputStream(uri,"w")).use{out->
                var offset=0
                while(offset<bytes.size){checkAccess();val size=minOf(32768,bytes.size-offset);out.write(bytes,offset,size);offset+=size}
                out.flush()
            }
            // Read back the exact bytes before exposing the new copy.
            requireNotNull(resolver.openInputStream(uri)).use{input->
                val scratch=ByteArray(32768)
                try{
                    var offset=0
                    while(offset<bytes.size){
                        checkAccess();val size=input.read(scratch,0,minOf(scratch.size,bytes.size-offset))
                        check(size>0)
                        for(i in 0 until size)check(scratch[i]==bytes[offset+i])
                        offset+=size
                    }
                    check(input.read()==-1)
                }finally{scratch.fill(0)}
            }
            checkAccess()
            val ready=ContentValues().apply{put(MediaStore.Images.Media.IS_PENDING,0)}
            check(resolver.update(uri,ready,null,null)==1)
            published=true
            uri
        }finally{
            // Only remove the row this operation inserted, never any pre-existing user file.
            if(!published)check(resolver.delete(uri,null,null)==1){"Pending download cleanup requires verification"}
        }
    }
}
