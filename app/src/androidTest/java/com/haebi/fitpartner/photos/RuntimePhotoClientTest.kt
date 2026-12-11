package com.haebi.fitpartner.photos

import android.graphics.Bitmap
import android.graphics.Color
import android.util.Base64
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.haebi.fitpartner.runtime.*
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.time.LocalDate

@RunWith(AndroidJUnit4::class)
class RuntimePhotoClientTest{
    @Test fun strictOwnerPhotoContractAndSharedEstimateDecoder()=runBlocking{
        val source=Bitmap.createBitmap(12,16,Bitmap.Config.ARGB_8888)
        source.eraseColor(Color.BLUE)
        val raw=try{ByteArrayOutputStream().use{check(source.compress(Bitmap.CompressFormat.PNG,100,it));it.toByteArray()}}finally{source.recycle()}
        val clean=ByteArrayInputStream(raw).use{PhotoSanitizer.sanitize(it)}
        val id="a".repeat(64);val date=LocalDate.of(2026,12,11)
        val memo="합성 메모"
        var wrong=false;var calls=0
        fun photo()=JSONObject().put("id",id).put("date",date.toString()).put("purpose","meal")
            .put("revision",2).put("width",clean.width).put("height",clean.height).put("state","ready").put("memo",memo)
        val transport=object:RuntimeTransport{
            override suspend fun call(uid:String,route:RuntimeRoute,body:JSONObject?):JSONObject{
                assertEquals("fixture-photo-owner",uid);calls++
                val j=requireNotNull(body)
                return when(route){
                    RuntimeRoute.MEDIA_CONSENT->{
                        assertEquals(setOf("version","accepted","expectedRevision"),j.keys().asSequence().toSet())
                        JSONObject().put("revision",3).put("photoConsent",false)
                    }
                    RuntimeRoute.MEDIA_UPLOAD->{
                        assertEquals(setOf("requestKey","date","purpose","memo","storageConsent","imageBase64"),j.keys().asSequence().toSet())
                        assertArrayEquals(clean.png,Base64.decode(j.getString("imageBase64"),Base64.NO_WRAP))
                        assertEquals(memo,j.getString("memo"));assertTrue(j.getBoolean("storageConsent"))
                        photo().put("replay",false)
                    }
                    RuntimeRoute.MEDIA_LIST->{
                        assertEquals(0,j.length());JSONObject().put("photos",JSONArray().put(photo()))
                    }
                    RuntimeRoute.MEDIA_READ->{
                        assertEquals(setOf("photoId"),j.keys().asSequence().toSet())
                        photo().put("width",if(wrong)13 else clean.width).put("imageBase64",Base64.encodeToString(clean.png,Base64.NO_WRAP))
                    }
                    RuntimeRoute.MEDIA_REMOVE->{
                        assertEquals(2L,j.getLong("expectedRevision"))
                        JSONObject().put("id",id).put("state","deleted").put("revision",4)
                    }
                    RuntimeRoute.MEAL_PHOTO->{
                        assertEquals(setOf("photoId","photoRevision","requestKey","aiConsentVersion","foodOnlyConfirmed"),j.keys().asSequence().toSet())
                        assertEquals(id,j.getString("photoId"));assertTrue(j.getBoolean("foodOnlyConfirmed"))
                        JSONObject().put("status","settled").put("replay",false).put("estimate",
                            JSONObject().put("status","estimated").put("estimated",true).put("requiresUserConfirmation",true)
                                .put("kcalMin",100).put("kcalMax",200).put("proteinMinG",5).put("proteinMaxG",10)
                                .put("carbMinG",10).put("carbMaxG",20).put("fatMinG",2).put("fatMaxG",5))
                    }
                    else->error("Unexpected route")
                }
            }
        }
        val client=RuntimePhotoClient(transport)
        try{
            val saved=requireNotNull(client.upload("fixture-photo-owner","fixture-photo-request-01",date,PhotoPurpose.MEAL,memo,clean).photo)
            assertEquals(memo,saved.memo)
            assertEquals(listOf(saved),client.list("fixture-photo-owner"))
            val view=client.read("fixture-photo-owner",saved)
            try{assertEquals(12,view.width);assertEquals(16,view.height)}finally{view.recycle()}
            wrong=true
            assertFalse(runCatching{client.read("fixture-photo-owner",saved)}.isSuccess)
            val r=RuntimeNutritionClient(transport).mealPhoto("fixture-photo-owner",id,2,"fixture-photo-ai-01")
            assertEquals(150,requireNotNull(r.range).midpoint().energyKcal)
            val revoked=client.consent("fixture-photo-owner",2,false)
            assertFalse(revoked.accepted)
            assertTrue(client.remove("fixture-photo-owner",saved).deleted)
            assertEquals(7,calls)
        }finally{clean.png.fill(0);raw.fill(0)}
        Unit
    }
}
