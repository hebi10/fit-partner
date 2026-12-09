package com.haebi.fitpartner.billing
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.haebi.fitpartner.ui.theme.FitPartnerTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ServicePreviewUiTest {
    @get:Rule val compose=createComposeRule()
    @Test fun notConfiguredNeverEnablesPurchaseOrRestore(){
        compose.setContent{FitPartnerTheme{ServicePreviewContent(false,{}){error("Must not query")}}}
        compose.onNodeWithTag("billing_not_configured").assertExists()
        compose.onNodeWithTag("billing_lookup").assertIsNotEnabled()
        compose.onNodeWithTag("billing_purchase").assertIsNotEnabled()
        compose.onNodeWithTag("billing_restore").assertIsNotEnabled()
    }
    @Test fun localizedFixturePriceDoesNotGrantAccess(){
        compose.setContent{FitPartnerTheme{ServicePreviewContent(true,{}){CatalogState.Price(MonthlyPrice("€8,49","EUR",8_490_000))}}}
        compose.onNodeWithTag("billing_lookup").performScrollTo().performClick()
        compose.waitUntil(5000){compose.onAllNodesWithTag("billing_local_price").fetchSemanticsNodes().isNotEmpty()}
        compose.onNodeWithTag("billing_local_price").assertTextContains("€8,49",substring=true)
        compose.onNodeWithTag("billing_purchase").assertIsNotEnabled()
        compose.onNodeWithTag("trial_unverified").assertExists()
    }
}
