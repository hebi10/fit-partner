package com.haebi.fitpartner.runtime

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.haebi.fitpartner.onboarding.*
import com.haebi.fitpartner.ui.theme.FitPartnerTheme
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RuntimeProfileUiTest{
    @get:Rule val compose=createComposeRule()
    private class FixtureAuth:AuthGateway{
        override val available=true
        override val production=true
        private var uid:String?=null
        override suspend fun authenticate(email:String,password:String,register:Boolean):String{
            uid="fixture-runtime-profile";return requireNotNull(uid)
        }
        override fun currentUid()=uid
        override fun signOut(){uid=null}
    }
    private class FixtureProfile:RuntimeProfileGateway{
        var draft:OnboardingDraft?=null;var rev=0L;var failSave=false
        override suspend fun get(uid:String)=RemoteProfile(rev,draft)
        override suspend fun save(uid:String,revision:Long,draft:OnboardingDraft):Long{
            check(revision==rev)
            if(failSave)error("Synthetic failure")
            this.draft=draft;rev++;return rev
        }
        override suspend fun status(uid:String)=RuntimeAccountStatus(draft!=null,rev,false,false,false,
            if(draft==null)"profile_required" else "consent_required",null,1000,setOf("profile"),rev)
    }
    @Test fun newProfileRequiresServerSaveAndReturningAccountLoadsStoredDraft(){
        val remote=FixtureProfile();val auth=FixtureAuth();val model=OnboardingViewModel(auth,remote)
        compose.setContent{FitPartnerTheme{OnboardingScreen(model)}}
        fun tap(tag:String){compose.onNodeWithTag(tag).performScrollTo().performClick()}
        fun login(){
            compose.onNodeWithTag("auth_email").performTextInput("runtime@example.invalid")
            compose.onNodeWithTag("auth_password").performTextInput("Test-only-123")
            tap("auth_login")
        }
        tap("onboarding_begin");login()
        compose.waitUntil(5000){model.state.value.stage==OnboardingStage.CONSENT&&!model.state.value.busy}
        tap("adult");tap("terms");tap("privacy");tap("onboarding_next")
        tap("goal_fitness");tap("onboarding_next");tap("experience_beginner");tap("days_3");tap("equipment_confirm");tap("restrictions_confirm");tap("onboarding_next")
        assertFalse(model.state.value.runtimeHome)
        remote.failSave=true;tap("onboarding_review_submit")
        compose.waitUntil(5000){model.state.value.serverError}
        assertFalse(model.state.value.runtimeHome)
        remote.failSave=false;tap("profile_reload")
        compose.waitUntil(5000){model.state.value.stage==OnboardingStage.CONSENT&&!model.state.value.busy}
        // Reuse entered consent/profile draft and explicitly re-review before saving.
        tap("onboarding_next");tap("onboarding_next");tap("onboarding_next");tap("onboarding_review_submit")
        compose.waitUntil(5000){model.state.value.runtimeHome}
        assertEquals(1L,remote.rev);assertFalse(requireNotNull(remote.draft).consent.healthDataAccepted)
        compose.runOnIdle{model.signOut()}
        compose.waitUntil(5000){model.state.value.stage==OnboardingStage.AUTH_REQUIRED}
        login();compose.waitUntil(5000){model.state.value.runtimeHome}
        assertEquals(3,model.state.value.draft.training.weeklyDays)
        assertEquals(1L,remote.rev)
        compose.runOnIdle{model.signOut()}
        assertFalse(model.state.value.runtimeHome)
    }
}
