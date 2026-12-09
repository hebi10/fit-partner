package com.haebi.fitpartner.catalog

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.haebi.fitpartner.ui.theme.FitPartnerTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ExerciseCatalogUiTest {
    @get:Rule val compose=createComposeRule()
    @Test fun searchDetailAndPendingGuidanceAreVisible() {
        compose.setContent { FitPartnerTheme { ExerciseCatalogScreen(onClose={}) } }
        compose.waitUntil(10000){compose.onAllNodesWithTag("catalog_query").fetchSemanticsNodes().isNotEmpty()}
        compose.onNodeWithTag("catalog_draft_notice").assertExists()
        compose.onNodeWithTag("catalog_query").performTextInput("벤치프레스")
        compose.onNodeWithTag("catalog_query").performImeAction()
        compose.onNodeWithTag("catalog_results").performScrollToNode(hasTestTag("catalog_item_bench-press"))
        compose.onNodeWithTag("catalog_item_bench-press").performClick()
        compose.onNodeWithTag("catalog_detail").assertExists()
        compose.onNodeWithTag("catalog_guidance_locked").assertExists()
        compose.onNodeWithTag("catalog_back").performClick()
        compose.onNodeWithTag("catalog_query").performTextClearance()
        compose.onNodeWithTag("catalog_query").performTextInput("no-such-exercise")
        compose.onNodeWithTag("catalog_query").performImeAction()
        compose.onNodeWithTag("catalog_results").performScrollToNode(hasTestTag("catalog_empty"))
        compose.onNodeWithTag("catalog_empty").assertExists()
    }
}
