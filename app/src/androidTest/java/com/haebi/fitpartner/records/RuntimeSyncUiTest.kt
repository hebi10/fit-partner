package com.haebi.fitpartner.records

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.haebi.fitpartner.health.*
import com.haebi.fitpartner.runtime.*
import com.haebi.fitpartner.ui.theme.FitPartnerTheme
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDate
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

@RunWith(AndroidJUnit4::class)
class RuntimeSyncUiTest{
    @get:Rule val compose=createComposeRule()
    @Test fun syncPreviewNeverWritesUntilConflictChoiceAndExplicitConfirmation(){
        val uid="fixture-sync-ui-"+UUID.randomUUID()
        val access=RuntimeRecordAccess(uid,{uid},{true})
        val repo=RuntimeRecordRepository(InstrumentationRegistry.getInstrumentation().targetContext,uid,{uid},{true})
        val day=LocalDate.of(2026,12,11)
        val account=RuntimeAccountStatus(true,1,false,false,false,"trial_expired",null,1000,setOf("recordSync"),1)
        val writes=AtomicInteger()
        val other=SyncEntry.checked(SyncKey("checkin",day.toString()),HealthSnapshot.encode(DailyCheckIn(day,"Asia/Seoul",weightGrams=72000)))
        fun meta()=JSONObject().put("consent",true).put("accountRevision",1).put("revision",1+writes.get())
            .put("epoch",0).put("exists",true).put("count",1)
        val client=RuntimeRecordSyncClient(object:RuntimeTransport{
            override suspend fun call(uid:String,route:RuntimeRoute,body:JSONObject?):JSONObject=when(route){
                RuntimeRoute.RECORDS_STATUS->meta()
                RuntimeRoute.RECORDS_READ->meta().put("entries",JSONArray().put(other.json()))
                RuntimeRoute.RECORDS_WRITE->{
                    val j=requireNotNull(body);assertEquals(1L,j.getLong("expectedRevision"))
                    val bundle=SyncBundle.decode(j.getJSONArray("entries"))
                    assertEquals(71000,HealthSnapshot.checkIn(requireNotNull(bundle.live.single().value)).weightGrams)
                    writes.incrementAndGet();meta()
                }
                else->error("Unexpected route")
            }
        })
        try{
            runBlocking{repo.saveCheckIn(null,DailyCheckIn(day,"Asia/Seoul",weightGrams=71000))}
            compose.setContent{FitPartnerTheme{Surface(Modifier.fillMaxSize()){
                RuntimeRecordSyncContent(account,access,client,false,{},{})
            }}}
            fun ready(tag:String){compose.waitUntil(15000){compose.onAllNodes(hasTestTag(tag) and isEnabled()).fetchSemanticsNodes().isNotEmpty()}}
            fun tap(tag:String){ready(tag);compose.onNodeWithTag(tag).performScrollTo().performClick()}
            tap("runtime_sync_status");tap("runtime_sync_preview")
            ready("runtime_sync_device_0")
            assertEquals(0,writes.get())
            compose.onNodeWithTag("runtime_sync_apply").assertIsNotEnabled()
            tap("runtime_sync_device_0");tap("runtime_sync_apply")
            assertEquals(0,writes.get())
            compose.onNodeWithTag("runtime_sync_confirm_apply").performClick()
            compose.waitUntil(15000){writes.get()==1&&compose.onAllNodesWithText("기기 기록과 서버 백업의 동기화를 확인했습니다.").fetchSemanticsNodes().isNotEmpty()}
            assertEquals(71000,runBlocking{repo.overview(day,com.haebi.fitpartner.report.ReportPeriod.DAILY,day).day.checkIn?.value?.weightGrams})
            assertEquals(2L,runBlocking{repo.localSyncSnapshot().baseline?.revision})
        }finally{runBlocking{repo.purge()}}
    }
}
