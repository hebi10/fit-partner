package com.haebi.fitpartner.community

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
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
class RuntimeBlockManagementTest{
    @get:Rule val compose=createComposeRule()
    @Test fun withdrawnConsentAllowsOwnUnblockOnlyAfterConfirmation(){
        val uid="fixture-block-ui";val id="a".repeat(64)
        val access=RuntimeRecordAccess(uid,{uid},{true})
        val account=RuntimeAccountStatus(true,3,false,false,false,"trial_expired",null,1000,setOf("mediaPublication"),1)
        val unblocks=AtomicInteger()
        val client=RuntimeCommunityClient(object:RuntimeTransport{
            override suspend fun call(uid:String,route:RuntimeRoute,body:JSONObject?):JSONObject{
                assertEquals("fixture-block-ui",uid);val b=requireNotNull(body)
                return when(route){
                    RuntimeRoute.COMMUNITY_BLOCKED->{
                        assertEquals(setOf("cursor","limit"),b.keys().asSequence().toSet())
                        JSONObject().put("items",if(unblocks.get()==0)JSONArray().put(JSONObject().put("id",id).put("revision",3).put("at",1000))else JSONArray())
                            .put("cursor",JSONObject.NULL)
                    }
                    RuntimeRoute.COMMUNITY_UNBLOCK->{
                        assertEquals(setOf("blockId","expectedRevision"),b.keys().asSequence().toSet())
                        assertEquals(id,b.getString("blockId"));assertEquals(3L,b.getLong("expectedRevision"))
                        unblocks.incrementAndGet()
                        JSONObject().put("id",id).put("revision",4).put("active",false)
                    }
                    else->error("Unexpected route")
                }
            }
        })
        compose.setContent{FitPartnerTheme{Surface(Modifier.fillMaxSize()){
            RuntimeCommunityContent(account,access,client,null,false,{},{})
        }}}
        fun ready(tag:String){compose.waitUntil(15000){compose.onAllNodes(hasTestTag(tag) and isEnabled()).fetchSemanticsNodes().isNotEmpty()}}
        fun tap(tag:String){ready(tag);compose.onNodeWithTag(tag).performScrollTo().assertIsDisplayed().performClick()}
        tap("runtime_community_section_blocks");tap("runtime_community_blocked_list")
        ready("runtime_community_unblock_"+id)
        compose.onNodeWithText("작성자 AAAAAAAAAA").assertExists()
        assertEquals(0,unblocks.get())
        tap("runtime_community_unblock_"+id)
        assertEquals(0,unblocks.get())
        compose.onNodeWithTag("runtime_community_confirm_unblock").assertIsEnabled().performClick()
        compose.waitUntil(15000){unblocks.get()==1&&compose.onAllNodesWithText("내 차단 해제를 확인했습니다.").fetchSemanticsNodes().isNotEmpty()}
        compose.onNodeWithTag("runtime_community_unblock_"+id).assertDoesNotExist()
    }
}
