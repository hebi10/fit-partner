package com.haebi.fitpartner.photos

import android.provider.MediaStore
import android.util.Base64
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.haebi.fitpartner.runtime.*
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.time.LocalDate
import java.util.zip.CRC32
import java.util.zip.DeflaterOutputStream

@RunWith(AndroidJUnit4::class)
class PrivatePhotoDownloadTest{
    private val id="a".repeat(64)
    private val date=LocalDate.of(2026,12,11)
    private fun png(metadata:Boolean=false):ByteArray{
        fun chunk(name:String,data:ByteArray):ByteArray{
            val type=name.toByteArray(Charsets.US_ASCII)
            return ByteBuffer.allocate(data.size+12).putInt(data.size).put(type).put(data)
                .putInt(CRC32().apply{update(type);update(data)}.value.toInt()).array()
        }
        val header=ByteBuffer.allocate(13).putInt(1).putInt(1).put(byteArrayOf(8,2,0,0,0)).array()
        val compressed=ByteArrayOutputStream().use{out->
            DeflaterOutputStream(out).use{it.write(byteArrayOf(0,20,40,60))}
            out.toByteArray()
        }
        return byteArrayOf(137.toByte(),80,78,71,13,10,26,10)+chunk("IHDR",header)+
            (if(metadata)chunk("tEXt","fixture".toByteArray())else byteArrayOf())+
            chunk("IDAT",compressed)+chunk("IEND",byteArrayOf())
    }
    @Test fun sanitizedDownloadWritesExactBytesToNewGalleryCopy()=runBlocking{
        val ctx=InstrumentationRegistry.getInstrumentation().targetContext
        val resolver=ctx.contentResolver
        val clean=png()
        val photo=RemotePhoto(id,PhotoPurpose.PROGRESS,date,2,1,1,state="ready",memo="합성 메모")
        validateDownloadPng(clean,1,1)
        assertFalse(runCatching{validateDownloadPng(png(true),1,1)}.isSuccess)
        assertFalse(runCatching{validateDownloadPng(clean+byteArrayOf(1),1,1)}.isSuccess)
        val corrupt=clean.copyOf().apply{this[lastIndex]=(this[lastIndex].toInt() xor 1).toByte()}
        assertFalse(runCatching{validateDownloadPng(corrupt,1,1)}.isSuccess)
        val store=PrivatePhotoDownload(ctx)
        assertFalse(runCatching{store.save(photo,clean){false}}.isSuccess)
        val uri=store.save(photo,clean){true}
        try{
            val restored=requireNotNull(resolver.openInputStream(uri)).use{it.readBytes()}
            assertArrayEquals(clean,restored)
            requireNotNull(resolver.query(uri,arrayOf(MediaStore.Images.Media.IS_PENDING,MediaStore.Images.Media.DISPLAY_NAME,MediaStore.Images.Media.RELATIVE_PATH),null,null,null)).use{
                assertTrue(it.moveToFirst());assertEquals(0,it.getInt(0))
                assertTrue(it.getString(1).matches(Regex("FitPartner_[a-f0-9-]{36}\\.png")))
                assertTrue(it.getString(2).startsWith("Pictures/FitPartner"))
            }
        }finally{resolver.delete(uri,null,null);clean.fill(0);corrupt.fill(0)}
        Unit
    }
    @Test fun memoEditKeepsImageRevisionAndRequiresFreshMatchingPng()=runBlocking{
        val clean=png()
        val saved=RemotePhoto(id,PhotoPurpose.PROGRESS,date,2,1,1,state="ready",memo="합성 메모")
        var version=1L;var memo=saved.memo
        fun row()=JSONObject().put("id",id).put("purpose","progress").put("date",date.toString())
            .put("revision",2).put("width",1).put("height",1).put("state","ready").put("memo",memo).put("memoRevision",version)
        val client=RuntimePhotoClient(object:RuntimeTransport{
            override suspend fun call(uid:String,route:RuntimeRoute,body:JSONObject?):JSONObject{
                assertEquals("fixture-owner",uid);val j=requireNotNull(body)
                return when(route){
                    RuntimeRoute.MEDIA_MEMO->{
                        assertEquals(setOf("photoId","expectedRevision","expectedMemoRevision","memo"),j.keys().asSequence().toSet())
                        assertEquals(2L,j.getLong("expectedRevision"));assertEquals(version,j.getLong("expectedMemoRevision"))
                        memo=j.getString("memo");version++;row()
                    }
                    RuntimeRoute.MEDIA_READ->row().put("imageBase64",Base64.encodeToString(clean,Base64.NO_WRAP))
                    else->error("Unexpected route")
                }
            }
        })
        try{
            val next=client.editMemo("fixture-owner",saved,"수정한 합성 메모")
            assertEquals(2L,next.memoRevision);assertTrue(samePhotoImage(next,saved))
            assertFalse(runCatching{client.readPng("fixture-owner",saved)}.isSuccess)
            val png=client.readPng("fixture-owner",next)
            try{assertArrayEquals(clean,png);validateDownloadPng(png,next.width,next.height)}finally{png.fill(0)}
            val cleared=client.editMemo("fixture-owner",next,"")
            assertEquals("",cleared.memo);assertEquals(3L,cleared.memoRevision)
        }finally{clean.fill(0)}
        Unit
    }
}
