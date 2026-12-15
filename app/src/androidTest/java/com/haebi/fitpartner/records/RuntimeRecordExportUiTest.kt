package com.haebi.fitpartner.records

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Surface
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.haebi.fitpartner.ui.theme.FitPartnerTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RuntimeRecordExportUiTest{
    @get:Rule val compose=createComposeRule()
    @Test fun explicitWarningAndConsentGuard(){
        val uid=mutableStateOf<String?>("fixture-export-ui")
        val allowed=mutableStateOf(true)
        val access=RuntimeRecordAccess("fixture-export-ui",{uid.value},{allowed.value})
        compose.setContent{FitPartnerTheme{Surface{Column{
            RuntimeRecordExportControls(access,false)
        }}}}
        val button=compose.onNodeWithTag("runtime_export_device_records")
        button.assertIsEnabled().performClick()
        compose.onNodeWithText("기기 기록 파일 저장").assertIsDisplayed()
        compose.onNodeWithText("취소").performClick()
        compose.onNodeWithText("기기 기록 파일 저장").assertDoesNotExist()
        compose.runOnIdle{allowed.value=false}
        button.assertIsNotEnabled()
        compose.runOnIdle{allowed.value=true;uid.value="fixture-different-account"}
        button.assertIsNotEnabled()
    }
}
