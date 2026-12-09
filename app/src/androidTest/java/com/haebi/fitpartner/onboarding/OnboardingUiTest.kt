package com.haebi.fitpartner.onboarding

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.haebi.fitpartner.ui.theme.FitPartnerTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class OnboardingUiTest {
    @get:Rule val compose=createComposeRule()
    @Test fun consentCannotBeSkippedAndOptionalConsentRemainsOptional() {
        val gateway=object:AuthGateway {
            override val available=true
            override suspend fun authenticate(email:String,password:String,register:Boolean)="ui-test-fixture"
            override fun signOut()=Unit
        }
        val model=OnboardingViewModel(gateway)
        compose.setContent { FitPartnerTheme { OnboardingScreen(model) } }
        fun tap(tag:String) {compose.onNodeWithTag(tag).performScrollTo().performClick()}
        tap("onboarding_begin")
        compose.onNodeWithTag("auth_email").performTextInput("ui@example.invalid")
        compose.onNodeWithTag("auth_password").performTextInput("Test-only-123")
        tap("auth_login")
        compose.waitUntil(5000){compose.onAllNodesWithTag("onboarding_consent").fetchSemanticsNodes().isNotEmpty()}
        tap("onboarding_next")
        compose.onNodeWithTag("onboarding_errors").assertExists()
        tap("adult");tap("terms");tap("privacy")
        tap("onboarding_next")
        compose.onNodeWithTag("onboarding_basic_profile").assertExists()
        compose.onNodeWithTag("height").assertDoesNotExist()
        tap("goal_fitness");tap("onboarding_next")
        tap("experience_beginner");tap("days_3");tap("equipment_confirm");tap("restrictions_confirm");tap("onboarding_next")
        compose.onNodeWithTag("onboarding_review").assertExists()
        tap("onboarding_review_submit")
        compose.onNodeWithTag("onboarding_reviewed").assertExists()
    }
}
