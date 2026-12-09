package com.haebi.fitpartner.session

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.haebi.fitpartner.ui.theme.FitPartnerTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class WorkoutPreviewUiTest {
    @get:Rule val compose=createComposeRule()
    @Test fun explicitSetAndSafetyStop() {
        compose.setContent { FitPartnerTheme { WorkoutPreviewContent(onClose={},enableTts=false) } }
        fun tap(tag:String){compose.onNodeWithTag(tag).performScrollTo().performClick()}
        compose.onNodeWithTag("voice_start").assertIsNotEnabled()
        tap("voice_safe");tap("voice_start");tap("voice_warmup")
        tap("voice_safe");tap("voice_begin_set");tap("voice_finish_set")
        compose.onNodeWithTag("voice_rest").assertExists()
        tap("voice_pause");tap("voice_safe");tap("voice_resume")
        tap("voice_stop")
        compose.onNodeWithTag("voice_terminal").assertExists()
        compose.onNodeWithTag("voice_resume").assertDoesNotExist()
    }
}
