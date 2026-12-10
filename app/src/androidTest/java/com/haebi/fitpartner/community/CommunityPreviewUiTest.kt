package com.haebi.fitpartner.community
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.haebi.fitpartner.ui.theme.FitPartnerTheme
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CommunityPreviewUiTest{
    @get:Rule val compose=createComposeRule()
    @Test fun termsAndPublicConsentGateSubmission(){
        var submitted=false
        val api=object:CommunityApi{
            override suspend fun call(action:String,body:JSONObject):Any=when(action){
                "enroll"->{assertTrue(body.getBoolean("adult"));assertTrue(body.getBoolean("termsAccepted"));JSONObject().put("enrolled",true)}
                "feed"->JSONObject().put("items",JSONArray()).put("next",JSONObject.NULL)
                "own"->JSONArray().apply{if(submitted)put(JSONObject().put("id","fixture").put("text","테스트 게시물 운동완료").put("state","pending_review").put("revision",1))}
                "blocked"->JSONArray()
                "attendance"->JSONObject().put("count",0)
                "submit"->{assertTrue(body.getBoolean("publicConsent"));submitted=true;JSONObject().put("state","pending_review")}
                else->error("Unexpected operation")
            }
        }
        compose.setContent{FitPartnerTheme{CommunityContent(api,{})}}
        compose.onNodeWithTag("community_enroll").assertIsNotEnabled()
        compose.onNodeWithTag("community_consent").performScrollTo().performClick()
        compose.onNodeWithTag("community_enroll").performScrollTo().performClick()
        compose.waitUntil(10000){compose.onAllNodesWithTag("community_submit").fetchSemanticsNodes().isNotEmpty()}
        compose.onNodeWithTag("community_submit").assertIsNotEnabled()
        compose.onNodeWithTag("community_public_consent").performScrollTo().performClick()
        compose.onNodeWithTag("community_submit").performScrollTo().performClick()
        compose.waitUntil(10000){compose.onAllNodesWithText("검토 대기 게시물로 등록했습니다.").fetchSemanticsNodes().isNotEmpty()}
        compose.onNodeWithTag("community_empty").assertExists()
        assertTrue(submitted)
    }
}
