package com.haebi.fitpartner.runtime

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.haebi.fitpartner.onboarding.*
import com.haebi.fitpartner.records.RuntimeRecordAccess
import com.haebi.fitpartner.records.RuntimeRecordRepository
import com.haebi.fitpartner.records.CachedWorkoutPlan
import com.haebi.fitpartner.session.*
import com.haebi.fitpartner.ui.theme.FitPartnerTheme
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

@RunWith(AndroidJUnit4::class)
class RuntimePlanScreenTest{
    @get:Rule val compose=createComposeRule()
    private val profile=OnboardingDraft(ConsentDraft(true,true,true,true,true),BasicProfileDraft(goal=Goal.FITNESS),
        TrainingProfileDraft(Experience.BEGINNER,3,emptySet(),true,emptySet(),true),RuntimeWorkoutFixture.zone)
    private fun home()=RuntimeHome(profile,RuntimeAccountStatus(true,1,false,false,true,"trial_not_started",null,
        System.currentTimeMillis(),setOf("profile","planGeneration"),1))
    private fun ready(tag:String){
        compose.waitUntil(15000){compose.onAllNodes(hasTestTag(tag) and isEnabled()).fetchSemanticsNodes().isNotEmpty()}
    }
    private fun tap(tag:String){
        ready(tag);compose.onNodeWithTag(tag).performScrollTo().performClick()
    }
    @Test fun unreviewedCatalogCannotLoadOrGenerateEvenWithServerFlag(){
        val uid="fixture-ui-blocked"
        val access=RuntimeRecordAccess(uid,{uid},{true})
        val calls=AtomicInteger()
        val client=RuntimePlanClient(object:RuntimeTransport{
            override suspend fun call(uid:String,route:RuntimeRoute,body:JSONObject?):JSONObject{
                calls.incrementAndGet();error("No request allowed")
            }
        })
        compose.setContent{FitPartnerTheme{Surface(Modifier.fillMaxSize()){
            Column(Modifier.verticalScroll(rememberScrollState())){
                RuntimePlanControls(home(),access,client,false,{},RuntimeWorkoutFixture.catalog(false),enableTts=false)
            }
        }}}
        compose.waitUntil(15000){compose.onAllNodesWithTag("runtime_plan_review_blocked").fetchSemanticsNodes().isNotEmpty()}
        compose.onNodeWithTag("runtime_plan_generate").assertDoesNotExist()
        compose.onNodeWithTag("runtime_plan_load").assertDoesNotExist()
        assertEquals(0,calls.get())
    }
    @Test fun consentAndSafetyGatePlanGenerationAndStartSession(){
        val uid="fixture-ui-plan-"+UUID.randomUUID()
        val access=RuntimeRecordAccess(uid,{uid},{true})
        val date=LocalDate.now(ZoneId.of(profile.timezone))
        val generateCalls=AtomicInteger()
        val refreshCalls=AtomicInteger()
        val transport=object:RuntimeTransport{
            override suspend fun call(uid:String,route:RuntimeRoute,body:JSONObject?):JSONObject=when(route){
                RuntimeRoute.PLAN_CURRENT->if(generateCalls.get()==0)JSONObject().put("status","none")
                    else JSONObject().put("status","ready").put("catalogVersion","fixture-runtime-catalog").put("plan",RuntimeWorkoutFixture.json(date))
                RuntimeRoute.PLAN_GENERATE->{
                    val request=requireNotNull(body)
                    assertTrue(request.getBoolean("trialConsent"))
                    assertFalse(request.getBoolean("activeSymptoms"))
                    assertEquals(1L,request.getLong("expectedProfileRevision"))
                    assertEquals(planIntentKey(1,date,listOf(0,2,4),true),request.getString("requestKey"))
                    generateCalls.incrementAndGet()
                    JSONObject().put("status","settled").put("replay",false).put("plan",RuntimeWorkoutFixture.json(date))
                        .put("catalogVersion","fixture-runtime-catalog").put("trialActivated",true).put("trialExpiresAt",System.currentTimeMillis()+604800000L)
                }
                else->error("Unexpected route")
            }
        }
        val repo=RuntimeRecordRepository(InstrumentationRegistry.getInstrumentation().targetContext,uid,{uid},{true})
        try{
            val client=RuntimePlanClient(transport)
            compose.setContent{FitPartnerTheme{Surface(Modifier.fillMaxSize()){
                Column(Modifier.verticalScroll(rememberScrollState())){
                    RuntimePlanControls(home(),access,client,false,{refreshCalls.incrementAndGet()},RuntimeWorkoutFixture.catalog(),enableTts=false)
                }
            }}}
            tap("runtime_plan_load")
            compose.waitUntil(15000){compose.onAllNodesWithTag("runtime_plan_generate").fetchSemanticsNodes().isNotEmpty()}
            compose.onNodeWithTag("runtime_plan_generate").assertIsNotEnabled()
            tap("runtime_plan_trial_consent")
            compose.onNodeWithTag("runtime_plan_generate").assertIsNotEnabled()
            tap("runtime_plan_safe");tap("runtime_plan_generate")
            ready("runtime_plan_session")
            assertEquals(1,generateCalls.get());assertEquals(1,refreshCalls.get())
            tap("runtime_plan_session")
            ready("guided_safe")
            compose.onNodeWithTag("guided_start").assertIsNotEnabled()
            tap("guided_safe");tap("guided_start");tap("guided_warmup")
            tap("guided_pause")
            ready("guided_close");tap("guided_close")
            tap("runtime_plan_session")
            ready("guided_safe")
            compose.onNodeWithTag("guided_resume").assertIsNotEnabled()
            tap("guided_safe");tap("guided_resume")
            ready("guided_stop");tap("guided_stop")
            compose.waitUntil(15000){compose.onAllNodesWithTag("guided_terminal").fetchSemanticsNodes().isNotEmpty()}
            tap("guided_close")
            assertEquals(1,generateCalls.get())
        }finally{runBlocking{repo.purge()}}
    }
    @Test fun offlineCachedPlanAndYesterdaySessionRemainRecoverableWithoutNetwork(){
        val uid="fixture-offline-ui-"+UUID.randomUUID()
        val access=RuntimeRecordAccess(uid,{uid},{true})
        val today=LocalDate.now(ZoneId.of(profile.timezone))
        val previous=today.minusDays(1)
        val repo=RuntimeRecordRepository(InstrumentationRegistry.getInstrumentation().targetContext,uid,{uid},{true})
        val day=RuntimeWorkoutFixture.verified(previous)
        val clock=ClockReading(1000,"fixture-old-controller")
        val saved=CachedWorkoutPlan(1,profile.timezone,RuntimeWorkoutFixture.plan(previous))
        val sessionId=runBlocking{
            repo.cachePlan(saved)
            var row=repo.openGuidedSession(day,profile.timezone,clock)
            suspend fun act(action:SessionAction){row=repo.dispatchGuidedSession(day,row,action,clock).record}
            act(SessionAction.Start(false));act(SessionAction.WarmupDone);act(SessionAction.BeginSet(false))
            act(SessionAction.FinishSet(requireNotNull(row.value.state.expectedSetId),SetResult(10,null,5)))
            row.value.state.sessionId
        }
        try{
            assertEquals(saved,runBlocking{repo.cachedPlan()})
            val offline=home().copy(account=home().account.copy(aiConsent=false,features=emptySet(),serviceState="verification_required"),offline=true)
            compose.setContent{FitPartnerTheme{Surface(Modifier.fillMaxSize()){
                Column(Modifier.verticalScroll(rememberScrollState())){
                    RuntimePlanControls(offline,access,null,false,{},RuntimeWorkoutFixture.catalog(),enableTts=false)
                }
            }}}
            ready("runtime_plan_resume_"+sessionId)
            compose.onNodeWithTag("runtime_plan_cached").assertExists()
                .assertTextEquals("이 기기에 저장된 계획 · 새 AI 요청 없이 이용")
            compose.onNodeWithTag("runtime_plan_load").assertDoesNotExist()
            compose.onNodeWithTag("runtime_plan_generate").assertDoesNotExist()
            tap("runtime_plan_resume_"+sessionId)
            ready("guided_safe");compose.onNodeWithTag("guided_resume").assertIsNotEnabled()
            compose.onNodeWithTag("guided_count").assertTextEquals("저장된 수행 세트 1/6")
            tap("guided_stop")
            compose.waitUntil(15000){compose.onAllNodesWithTag("guided_terminal").fetchSemanticsNodes().isNotEmpty()}
            tap("guided_close")
            compose.waitUntil(15000){compose.onAllNodesWithTag("runtime_plan_resume_"+sessionId).fetchSemanticsNodes().isEmpty()}
        }finally{runBlocking{repo.purge()}}
    }
}
