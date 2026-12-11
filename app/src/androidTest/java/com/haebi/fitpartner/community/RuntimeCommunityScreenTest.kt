package com.haebi.fitpartner.community

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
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
class RuntimeCommunityScreenTest{
    @get:Rule val compose=createComposeRule()
    private val uid="fixture-community-ui"
    private val access=RuntimeRecordAccess(uid,{uid},{true})
    private fun account(allowed:Boolean)=RuntimeAccountStatus(true,2,false,allowed,false,"trial_expired",null,1000,setOf("mediaPublication"),1)
    private fun ready(tag:String){compose.waitUntil(15000){compose.onAllNodes(hasTestTag(tag) and isEnabled()).fetchSemanticsNodes().isNotEmpty()}}
    private fun tap(tag:String){ready(tag);compose.onNodeWithTag(tag).performScrollTo().assertIsDisplayed().performClick()}
    @Test fun postMustBeExplicitlyConfirmedAndShownAsPending(){
        val id="a".repeat(64);val submissions=AtomicInteger()
        val transport=object:RuntimeTransport{
            override suspend fun call(uid:String,route:RuntimeRoute,body:JSONObject?):JSONObject=when(route){
                RuntimeRoute.COMMUNITY_SUBMIT->{
                    val j=requireNotNull(body);assertTrue(j.getBoolean("publicConsent"));assertTrue(j.isNull("photoId"))
                    assertEquals("합성 운동",j.getString("caption"));submissions.incrementAndGet()
                    JSONObject().put("id",id).put("state","pending_review").put("revision",1)
                }
                RuntimeRoute.COMMUNITY_MINE->JSONObject().put("items",JSONArray().put(JSONObject().put("id",id)
                    .put("state","pending_review").put("revision",1).put("createdAt",1000).put("caption","합성 운동")
                    .put("hasImage",false).put("sourceReady",true))).put("cursor",JSONObject.NULL)
                else->error("Unexpected route")
            }
        }
        compose.setContent{FitPartnerTheme{Surface(Modifier.fillMaxSize()){
            RuntimeCommunityContent(account(true),access,RuntimeCommunityClient(transport),null,false,{},{})
        }}}
        tap("runtime_community_section_compose")
        compose.onNodeWithTag("runtime_community_submit").assertIsNotEnabled()
        val input=compose.onNodeWithTag("runtime_community_caption")
        input.performScrollTo().performTextInput("합성 운동")
        input.assertTextContains("합성 운동",substring=true)
        input.performImeAction()
        compose.waitUntil(15000){compose.onAllNodes(hasTestTag("runtime_community_caption") and isNotFocused()).fetchSemanticsNodes().isNotEmpty()}
        compose.onNodeWithTag("runtime_community_submit").assertIsNotEnabled()
        tap("runtime_community_public_consent")
        compose.onNodeWithTag("runtime_community_public_consent").assertIsOn()
        compose.onNodeWithTag("runtime_community_submit").assertIsEnabled()
        tap("runtime_community_submit")
        compose.waitUntil(15000){submissions.get()==1&&compose.onAllNodesWithText("검토 대기",substring=false).fetchSemanticsNodes().isNotEmpty()}
        assertEquals(1,submissions.get())
    }
    @Test fun ordinaryAccountDoesNotReceiveModeratorEntry(){
        val roleChecks=AtomicInteger()
        val transport=object:RuntimeTransport{
            override suspend fun call(uid:String,route:RuntimeRoute,body:JSONObject?):JSONObject{
                assertEquals(RuntimeRoute.COMMUNITY_ROLE,route);roleChecks.incrementAndGet()
                return JSONObject().put("moderator",false)
            }
        }
        compose.setContent{FitPartnerTheme{Surface(Modifier.fillMaxSize()){
            Column(Modifier.verticalScroll(rememberScrollState())){
                RuntimeModerationControls(account(true),access,RuntimeCommunityClient(transport),false)
            }
        }}}
        tap("runtime_moderation_role")
        compose.waitUntil(15000){roleChecks.get()==1&&compose.onAllNodesWithText("관리자 검토 권한이 없습니다.").fetchSemanticsNodes().isNotEmpty()}
        compose.onNodeWithTag("runtime_moderation_open").assertDoesNotExist()
    }
}
