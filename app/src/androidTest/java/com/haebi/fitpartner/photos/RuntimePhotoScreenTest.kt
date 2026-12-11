package com.haebi.fitpartner.photos

import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.haebi.fitpartner.records.RuntimeRecordAccess
import com.haebi.fitpartner.runtime.*
import com.haebi.fitpartner.ui.theme.FitPartnerTheme
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.atomic.AtomicInteger

@RunWith(AndroidJUnit4::class)
class RuntimePhotoScreenTest{
    @get:Rule val compose=createComposeRule()
    @Test fun consentWithdrawnStillAllowsOwnerDeletionButNotReadOrUpload(){
        val uid="fixture-photo-screen"
        val access=RuntimeRecordAccess(uid,{uid},{true})
        val account=RuntimeAccountStatus(true,3,false,false,true,"paid_active",null,1000,setOf("privateMedia","mealPhoto"),1)
        val id="b".repeat(64)
        val deletes=AtomicInteger()
        val transport=object:RuntimeTransport{
            override suspend fun call(uid:String,route:RuntimeRoute,body:JSONObject?):JSONObject=when(route){
                RuntimeRoute.MEDIA_LIST->JSONObject().put("photos",if(deletes.get()==0)JSONArray().put(
                    JSONObject().put("id",id).put("date","2026-12-11").put("purpose","progress")
                        .put("revision",2).put("width",12).put("height",16).put("state","ready"))else JSONArray())
                RuntimeRoute.MEDIA_REMOVE->{
                    assertEquals(id,body!!.getString("photoId"));assertEquals(2L,body.getLong("expectedRevision"))
                    deletes.incrementAndGet();JSONObject().put("id",id).put("state","deleted").put("revision",4)
                }
                else->error("Consent withdrawn: unexpected route")
            }
        }
        compose.setContent{FitPartnerTheme{Surface(Modifier.fillMaxSize()){
            RuntimePhotoContent(account,access,RuntimePhotoClient(transport),RuntimeNutritionClient(transport),"Asia/Seoul",false,{},{})
        }}}
        fun ready(tag:String){compose.waitUntil(15000){compose.onAllNodes(hasTestTag(tag) and isEnabled()).fetchSemanticsNodes().isNotEmpty()}}
        fun tap(tag:String){ready(tag);compose.onNodeWithTag(tag).performScrollTo().performClick()}
        tap("runtime_photo_list")
        ready("runtime_photo_delete_"+id)
        compose.onNodeWithTag("runtime_photo_picker").assertDoesNotExist()
        compose.onNodeWithTag("runtime_photo_view_"+id).assertDoesNotExist()
        tap("runtime_photo_delete_"+id)
        compose.onNodeWithText("삭제",substring=false).performClick()
        compose.waitUntil(15000){deletes.get()==1&&compose.onAllNodesWithText("서버 사진 삭제를 확인했습니다.").fetchSemanticsNodes().isNotEmpty()}
        compose.onNodeWithTag("runtime_photo_count").assertTextEquals("저장된 사진 0장")
    }
}
