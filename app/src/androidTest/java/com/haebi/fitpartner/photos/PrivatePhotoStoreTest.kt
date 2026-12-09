package com.haebi.fitpartner.photos

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.time.LocalDate
import java.util.UUID
import java.util.zip.CRC32
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PrivatePhotoStoreTest{
    private fun inputWithMetadata():ByteArray{
        val bitmap=Bitmap.createBitmap(32,48,Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(Color.GRAY)
        val png=try{ByteArrayOutputStream().use{check(bitmap.compress(Bitmap.CompressFormat.PNG,100,it));it.toByteArray()}}finally{bitmap.recycle()}
        // Synthetic tEXt location marker only. Insert a CRC-valid chunk after IHDR.
        val kind="tEXt".toByteArray(Charsets.US_ASCII)
        val data="Location\u0000SYNTHETIC-LOCATION".toByteArray(Charsets.US_ASCII)
        val crc=CRC32().apply{update(kind);update(data)}
        val out=ByteArrayOutputStream()
        DataOutputStream(out).use{it.write(png,0,33);it.writeInt(data.size);it.write(kind);it.write(data);it.writeInt(crc.value.toInt());it.write(png,33,png.size-33)}
        return out.toByteArray()
    }
    @Test fun sanitizeCopyOwnerIsolationRevisionAndDeletion(){
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val namespace="fp-demo-${UUID.randomUUID()}"
        val owner=PhotoAccess("fixture-photo-a",true,true)
        val other=PhotoAccess("fixture-photo-b",true,true)
        val source=inputWithMetadata()
        val marker="SYNTHETIC-LOCATION"
        try{
            val store=PrivatePhotoStore(context,namespace)
            assertTrue(source.toString(Charsets.ISO_8859_1).contains(marker))
            val saved=ByteArrayInputStream(source).use{store.add(owner,LocalDate.of(2026,12,9),"테스트",it)}
            assertEquals(1L,saved.revision)
            val reopened=PrivatePhotoStore(context,namespace)
            val copy=requireNotNull(reopened.get(owner,saved.id))
            assertFalse(copy.png.toString(Charsets.ISO_8859_1).contains(marker))
            assertTrue(source.toString(Charsets.ISO_8859_1).contains(marker))
            val bitmap=requireNotNull(BitmapFactory.decodeByteArray(copy.png,0,copy.png.size))
            try{assertEquals(32,bitmap.width);assertEquals(48,bitmap.height)}finally{bitmap.recycle()}
            assertNull(reopened.get(other,saved.id))
            assertTrue(reopened.list(other).isEmpty())
            assertFalse(reopened.delete(other,saved.id,1))
            assertEquals(2L,reopened.editMemo(owner,saved.id,1,"테스트 수정").revision)
            assertTrue(runCatching{reopened.editMemo(owner,saved.id,1,"stale")}.isFailure)
            assertFalse(reopened.delete(owner,saved.id,1))
            val withdrawn=owner.copy(photoConsent=false)
            assertTrue(runCatching{reopened.get(withdrawn,saved.id)}.isFailure)
            assertTrue(reopened.delete(withdrawn,saved.id,2))
            assertTrue(reopened.list(owner).isEmpty())
            assertTrue(runCatching{reopened.get(owner,"../private")}.isFailure)
        }finally{File(context.noBackupFilesDir,namespace).deleteRecursively()}
    }
    @Test fun invalidFileAndMissingConsentAreRejectedWithoutWriting(){
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val namespace="fp-demo-${UUID.randomUUID()}"
        val owner=PhotoAccess("fixture-photo-a",true,true)
        try{
            val store=PrivatePhotoStore(context,namespace)
            assertTrue(runCatching{store.add(owner,LocalDate.now(),"",ByteArrayInputStream("not an image".toByteArray()))}.isFailure)
            assertTrue(runCatching{store.add(owner.copy(adult=false),LocalDate.now(),"",ByteArrayInputStream(inputWithMetadata()))}.isFailure)
            assertTrue(store.list(owner).isEmpty())
        }finally{File(context.noBackupFilesDir,namespace).deleteRecursively()}
    }
}
