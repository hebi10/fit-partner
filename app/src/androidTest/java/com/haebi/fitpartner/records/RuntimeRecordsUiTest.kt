package com.haebi.fitpartner.records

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
import com.haebi.fitpartner.navigation.AppTab
import com.haebi.fitpartner.report.ReportPeriod
import com.haebi.fitpartner.ui.theme.FitPartnerTheme
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class RuntimeRecordsUiTest{
    @get:Rule val compose=createComposeRule()
    @Test fun actualLocalInputAndReportUseSameEncryptedRecords(){
        val uid="fixture-ui-record-"+UUID.randomUUID()
        val access=RuntimeRecordAccess(uid,{uid},{true})
        val repo=RuntimeRecordRepository(InstrumentationRegistry.getInstrumentation().targetContext,uid,{uid},{true})
        val zone="Asia/Seoul"
        try{
            compose.setContent{FitPartnerTheme{Surface(Modifier.fillMaxSize()){Column(Modifier.verticalScroll(rememberScrollState())){
                RuntimeRecordControls(AppTab.STATUS,access,zone,true,false)
            }}}}
            fun ready(tag:String){compose.waitUntil(15000){compose.onAllNodes(hasTestTag(tag) and isEnabled()).fetchSemanticsNodes().isNotEmpty()}}
            fun tap(tag:String){ready(tag);compose.onNodeWithTag(tag).performScrollTo().assertIsDisplayed().performClick()}
            fun waitFor(tag:String){compose.waitUntil(15000){compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()}}
            tap("runtime_health_open");ready("runtime_weight")
            val weight=compose.onNodeWithTag("runtime_weight")
            weight.performScrollTo().performTextInput("71.5")
            weight.assertTextContains("71.5",substring=true)
            weight.performImeAction()
            compose.waitUntil(15000){compose.onAllNodes(hasTestTag("runtime_weight") and isNotFocused()).fetchSemanticsNodes().isNotEmpty()}
            tap("runtime_save_check")
            // Both an explicit error and a success are terminal UI outcomes; never mistake either for a timeout.
            waitFor("runtime_record_message")
            ready("runtime_record_close")
            compose.onNodeWithTag("runtime_record_message").assertTextEquals("신체 기록을 저장했습니다.")
            tap("runtime_record_close");tap("runtime_report_open");waitFor("runtime_report_counts")
            compose.onNodeWithTag("runtime_report_counts").assertExists()
            val day=LocalDate.now(ZoneId.of(zone))
            val result=runBlocking{repo.overview(day,ReportPeriod.DAILY,day)}
            assertEquals(71500,result.day.checkIn?.value?.weightGrams)
            assertEquals(1,result.report.checkInDays)
            tap("runtime_record_close")
        }finally{runBlocking{repo.purge()}}
    }
}
