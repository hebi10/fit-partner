package com.haebi.fitpartner.photos

import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.time.LocalDate
import java.util.UUID
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class EncryptedPhotoVaultTest{
    private fun image():ByteArray{
        val bitmap=Bitmap.createBitmap(32,48,Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(Color.GRAY)
        return try{ByteArrayOutputStream().use{check(bitmap.compress(Bitmap.CompressFormat.PNG,100,it));it.toByteArray()}}finally{bitmap.recycle()}
    }
    @Test fun selectedCopyEncryptedAccountScopedAndTamperDetected(){
        val ctx=InstrumentationRegistry.getInstrumentation().targetContext
        val ns="fp-demo-${UUID.randomUUID()}"
        val owner="fixture-photo-"+"a".repeat(64)
        val a=EncryptedPhotoVault(ctx,owner,ns)
        val b=EncryptedPhotoVault(ctx,"fixture-photo-"+"b".repeat(64),ns)
        val source=image()
        try{
            assertTrue(runCatching{ByteArrayInputStream(source).use{a.importSelected(false,LocalDate.now(),it)}}.isFailure)
            val record=ByteArrayInputStream(source).use{a.importSelected(true,LocalDate.of(2026,12,9),it)}
            assertTrue(b.list(true).isEmpty());assertNull(b.get(true,record.id))
            val reopened=EncryptedPhotoVault(ctx,owner,ns)
            assertEquals(record,reopened.list(true).single())
            val copy=requireNotNull(reopened.get(true,record.id))
            assertEquals(32,copy.record.width);assertEquals(48,copy.record.height)
            val stored=File(ctx.noBackupFilesDir,ns).walkTopDown().first{it.isFile&&it.name.endsWith(".bin")}
            val raw=stored.readBytes()
            assertFalse(raw.toString(Charsets.ISO_8859_1).contains("2026-12-09"))
            assertFalse(raw.toString(Charsets.ISO_8859_1).contains("iVBORw0KGgo"))
            assertTrue(runCatching{reopened.get(false,record.id)}.isFailure)
            raw[raw.lastIndex]=(raw.last().toInt() xor 1).toByte();stored.writeBytes(raw)
            assertTrue(runCatching{reopened.get(true,record.id)}.isFailure)
            assertTrue(reopened.purgeAll());assertTrue(reopened.list(true).isEmpty())
        }finally{a.purgeAll();b.purgeAll()}
    }
}
