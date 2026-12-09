package com.haebi.fitpartner.onboarding

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

data class OnboardingUiState(
    val stage: OnboardingStage = OnboardingStage.WELCOME,
    val draft: OnboardingDraft = OnboardingDraft(),
    val issues: Set<ValidationIssue> = emptySet(),
    val authenticating: Boolean = false,
    val authError: Boolean = false,
    val reviewed: Boolean = false
)

class OnboardingViewModel(private val auth: AuthGateway) : ViewModel() {
    private val coordinator = OnboardingCoordinator()
    private val mutable = MutableStateFlow(OnboardingUiState())
    val state = mutable.asStateFlow()
    val authAvailable get() = auth.available

    private fun publish(issues: Set<ValidationIssue> = emptySet(), reviewed: Boolean = false) {
        mutable.value = OnboardingUiState(coordinator.stage, coordinator.draft, issues, reviewed = reviewed)
    }
    fun next() {
        if (mutable.value.authenticating) return
        publish(coordinator.next())
    }
    fun back() {
        if (mutable.value.authenticating) return
        coordinator.back()
        publish()
    }
    fun authenticate(email: String, password: String, register: Boolean) {
        if (!auth.available || coordinator.stage != OnboardingStage.AUTH_REQUIRED || mutable.value.authenticating) return
        if (email.isBlank() || password.length !in 8..128) {
            mutable.value = mutable.value.copy(authError = true); return
        }
        mutable.value = mutable.value.copy(authenticating = true, authError = false)
        viewModelScope.launch {
            try {
                coordinator.onVerifiedSession(auth.authenticate(email.trim(), password, register))
                publish()
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) {
                auth.signOut()
                coordinator.signOut()
                publish()
                mutable.value = mutable.value.copy(authError = true)
            }
        }
    }
    fun consent(value: ConsentDraft) { coordinator.updateConsent(value); publish() }
    fun basic(value: BasicProfileDraft) { coordinator.updateBasic(value); publish() }
    fun training(value: TrainingProfileDraft) { coordinator.updateTraining(value); publish() }
    fun review() {
        if (coordinator.stage != OnboardingStage.REVIEW) return
        val issues = OnboardingValidation.all(coordinator.draft)
        // Verify input locally only. Never grant entitlement or start a trial.
        publish(issues, reviewed = issues.isEmpty())
    }
    suspend fun demoCommunityToken():String? {
        val before=mutable.value
        if(!before.reviewed||before.stage!=OnboardingStage.REVIEW||!before.draft.consent.adultConfirmed||!before.draft.consent.termsAccepted)return null
        val token=auth.demoIdentityToken()
        return if(mutable.value===before)token else null
    }
    fun signOut() {
        if (mutable.value.authenticating) return
        auth.signOut()
        coordinator.signOut()
        publish()
    }
    override fun onCleared() { auth.signOut(); coordinator.signOut(); super.onCleared() }
}
