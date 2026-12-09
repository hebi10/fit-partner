package com.haebi.fitpartner.report

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.haebi.fitpartner.ui.theme.FitPartnerTheme
import java.time.LocalDate
import java.util.UUID
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ReportPreviewUiTest{
    @get:Rule val compose=createComposeRule()
    @Test fun emptyReportAndPeriodDetail(){
        val name="fp-demo-${UUID.randomUUID()}.db"
        try{
            compose.setContent{FitPartnerTheme{ReportPreviewContent({},LocalDate.of(2026,12,9),name)}}
            compose.waitUntil(15000){compose.onAllNodesWithTag("report_empty").fetchSemanticsNodes().isNotEmpty()}
            compose.onNodeWithTag("report_period_DAILY").performClick()
            compose.waitUntil(15000){compose.onAllNodesWithTag("report_empty").fetchSemanticsNodes().isNotEmpty()}
            compose.onNodeWithTag("report_detail_open").performScrollTo().performClick()
            compose.onNodeWithText("보고서 상세").assertExists()
            compose.onNodeWithTag("report_detail_back").performScrollTo().performClick()
            compose.onNodeWithTag("report_detail_open").assertExists()
        }finally{InstrumentationRegistry.getInstrumentation().targetContext.deleteDatabase(name)}
    }
}
