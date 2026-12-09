package com.haebi.fitpartner.health

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.haebi.fitpartner.ui.theme.FitPartnerTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class HealthPreviewUiTest {
    @get:Rule val compose=createComposeRule()
    @Test fun savesReloadsAndDeletesFixtureCheckIn(){
        val name="fp-demo-${UUID.randomUUID()}.db"
        try{
            compose.setContent {FitPartnerTheme{HealthPreviewContent(onClose={},dbName=name)}}
            fun waitForText(value:String){compose.waitUntil(15000){compose.onAllNodesWithText(value,substring=true).fetchSemanticsNodes().isNotEmpty()}}
            fun tap(tag:String){compose.onNodeWithTag(tag).performScrollTo().performClick()}
            compose.waitUntil(15000){compose.onAllNodes(hasTestTag("health_save_check") and isEnabled()).fetchSemanticsNodes().isNotEmpty()}
            tap("health_save_check");waitForText("예시 상태 저장 완료")
            tap("health_reload");waitForText("로컬 DB 재조회 완료")
            tap("health_delete_check");compose.onNodeWithTag("health_confirm_delete").performClick();waitForText("예시 상태 삭제 완료")
            compose.onNodeWithTag("health_check_status").assertTextContains("삭제된 테스트 날짜",substring=true)
        }finally{InstrumentationRegistry.getInstrumentation().targetContext.deleteDatabase(name)}
    }
}
