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
import java.time.LocalDate
import java.util.concurrent.atomic.AtomicInteger

@RunWith(AndroidJUnit4::class)
class RuntimeChallengeScreenTest{
    @get:Rule val compose=createComposeRule()
    @Test fun shareOnlySelectedCreditedDayAfterExplicitConfirmation(){
        val uid="fixture-challenge-ui"
        val access=RuntimeRecordAccess(uid,{uid},{true})
        val account=RuntimeAccountStatus(true,3,false,true,false,"trial_expired",null,1000,
            setOf("workoutChallenge","mediaPublication","planGeneration"),1,true)
        val shares=AtomicInteger()
        val client=RuntimeCommunityClient(object:RuntimeTransport{
            override suspend fun call(uid:String,route:RuntimeRoute,body:JSONObject?):JSONObject=when(route){
                RuntimeRoute.CHALLENGE_WEEK->JSONObject().put("consent",true).put("accountRevision",3)
                    .put("today","2026-12-11").put("weekStart","2026-12-07").put("goal",3)
                    .put("days",JSONArray().apply{for(i in 0L..6L)put(JSONObject()
                        .put("date",LocalDate.of(2026,12,7).plusDays(i).toString()).put("credited",i==4L))})
                RuntimeRoute.COMMUNITY_SUBMIT_SUMMARY->{
                    val b=requireNotNull(body);assertEquals(setOf("requestKey","date","publicConsent"),b.keys().asSequence().toSet())
                    assertEquals("2026-12-11",b.getString("date"));assertTrue(b.getBoolean("publicConsent"))
                    shares.incrementAndGet()
                    JSONObject().put("id","a".repeat(64)).put("state","pending_review").put("revision",1)
                }
                else->error("Unexpected route")
            }
        })
        compose.setContent{FitPartnerTheme{Surface(Modifier.fillMaxSize()){
            RuntimeChallengeContent(account,access,client,false,{},{})
        }}}
        fun ready(tag:String){compose.waitUntil(15000){compose.onAllNodes(hasTestTag(tag) and isEnabled()).fetchSemanticsNodes().isNotEmpty()}}
        fun tap(tag:String){ready(tag);compose.onNodeWithTag(tag).performScrollTo().assertIsDisplayed().performClick()}
        tap("runtime_challenge_load")
        ready("runtime_challenge_share_4")
        compose.onNodeWithTag("runtime_challenge_count").assertTextEquals("이번 주 출석 1 / 목표 3일")
        compose.onNodeWithTag("runtime_challenge_share_0").assertDoesNotExist()
        assertEquals(0,shares.get())
        tap("runtime_challenge_share_4")
        assertEquals(0,shares.get())
        compose.onNodeWithTag("runtime_challenge_confirm_share").assertIsEnabled().performClick()
        compose.waitUntil(15000){shares.get()==1&&compose.onAllNodesWithText("운동 요약 공개 검토 요청을 접수했습니다. 승인 전에는 공개되지 않습니다.").fetchSemanticsNodes().isNotEmpty()}
        compose.onNodeWithTag("runtime_challenge_share_4").assertIsNotEnabled()
    }
}
