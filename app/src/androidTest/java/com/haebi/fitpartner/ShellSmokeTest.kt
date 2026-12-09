package com.haebi.fitpartner

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.haebi.fitpartner.navigation.AppTab
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ShellSmokeTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test fun defaultAndAllFiveTabs() {
        compose.onNodeWithTag("shell_preview").performClick()
        compose.onNodeWithTag("screen_workout").assertIsDisplayed()
        AppTab.entries.forEach {
            compose.onNodeWithTag("tab_" + it.key).performClick().assertIsSelected()
            compose.onNodeWithTag("screen_" + it.key).assertIsDisplayed()
        }
    }

    @Test fun recreationKeepsTabAndBackReturnsToWorkout() {
        compose.onNodeWithTag("shell_preview").performClick()
        compose.onNodeWithTag("tab_settings").performClick()
        compose.activityRule.scenario.recreate()
        compose.waitForIdle()
        compose.onNodeWithTag("screen_settings").assertIsDisplayed()
        compose.runOnUiThread { (compose.activity as ComponentActivity).onBackPressedDispatcher.onBackPressed() }
        compose.onNodeWithTag("screen_workout").assertIsDisplayed()
    }
}
