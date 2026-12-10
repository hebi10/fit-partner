package com.haebi.fitpartner.onboarding

/** In-memory state only. The authenticated session adapter is still a follow-up. */
class OnboardingCoordinator {
    private var sessionUid: String? = null
    var stage: OnboardingStage = OnboardingStage.WELCOME
        private set
    var draft: OnboardingDraft = OnboardingDraft()
        private set

    fun begin() {
        stage = if (sessionUid == null) OnboardingStage.AUTH_REQUIRED else OnboardingStage.CONSENT
    }

    /** Called by the trusted auth adapter after verification, never from profile input. */
    fun onVerifiedSession(uid: String) {
        require(uid.isNotBlank())
        if (sessionUid != uid) {
            draft = OnboardingDraft()
            sessionUid = uid
            stage = OnboardingStage.CONSENT
        }
    }

    fun restoreServerProfile(value: OnboardingDraft) {
        check(sessionUid != null && OnboardingValidation.all(value).isEmpty())
        draft = value
        stage = OnboardingStage.REVIEW
    }

    fun editServerProfile() {
        check(sessionUid != null)
        stage = OnboardingStage.CONSENT
    }

    fun signOut() {
        sessionUid = null
        draft = OnboardingDraft()
        stage = OnboardingStage.AUTH_REQUIRED
    }

    fun updateConsent(value: ConsentDraft) {
        check(sessionUid != null)
        val basic = if (value.healthDataAccepted) draft.basic else draft.basic.copy(heightCm = "", weightKg = "")
        val training = if (value.healthDataAccepted) draft.training else draft.training.copy(
            restrictions = emptySet(), restrictionsConfirmed = false
        )
        draft = draft.copy(consent = value, basic = basic, training = training)
        // A consent or identity change invalidates prior review; no background AI activation.
        stage = OnboardingStage.CONSENT
    }

    fun updateBasic(value: BasicProfileDraft) {
        check(sessionUid != null)
        draft = draft.copy(basic = if (draft.consent.healthDataAccepted) value else value.copy(heightCm = "", weightKg = ""))
        if (stage == OnboardingStage.REVIEW) stage = OnboardingStage.BASIC_PROFILE
    }

    fun updateTraining(value: TrainingProfileDraft) {
        check(sessionUid != null)
        val copied = value.copy(
            equipmentIds = value.equipmentIds.toSet(),
            restrictions = if (draft.consent.healthDataAccepted) value.restrictions.toSet() else emptySet()
        )
        draft = draft.copy(training = copied)
        if (stage == OnboardingStage.REVIEW) stage = OnboardingStage.TRAINING_PROFILE
    }

    fun setTimezone(value: String) {
        check(sessionUid != null)
        draft = draft.copy(timezone = value)
    }

    fun next(): Set<ValidationIssue> {
        if (sessionUid == null) {
            stage = OnboardingStage.AUTH_REQUIRED
            return emptySet()
        }
        val issues = when (stage) {
            OnboardingStage.CONSENT -> OnboardingValidation.consent(draft.consent)
            OnboardingStage.BASIC_PROFILE -> OnboardingValidation.basic(draft.basic, draft.consent.healthDataAccepted)
            OnboardingStage.TRAINING_PROFILE, OnboardingStage.REVIEW -> OnboardingValidation.all(draft)
            else -> emptySet()
        }
        if (issues.isNotEmpty()) return issues
        stage = when (stage) {
            OnboardingStage.WELCOME, OnboardingStage.AUTH_REQUIRED -> OnboardingStage.CONSENT
            OnboardingStage.CONSENT -> OnboardingStage.BASIC_PROFILE
            OnboardingStage.BASIC_PROFILE -> OnboardingStage.TRAINING_PROFILE
            OnboardingStage.TRAINING_PROFILE, OnboardingStage.REVIEW -> OnboardingStage.REVIEW
        }
        return emptySet()
    }

    fun back() {
        stage = when (stage) {
            OnboardingStage.WELCOME -> OnboardingStage.WELCOME
            OnboardingStage.AUTH_REQUIRED -> OnboardingStage.WELCOME
            OnboardingStage.CONSENT -> OnboardingStage.AUTH_REQUIRED
            OnboardingStage.BASIC_PROFILE -> OnboardingStage.CONSENT
            OnboardingStage.TRAINING_PROFILE -> OnboardingStage.BASIC_PROFILE
            OnboardingStage.REVIEW -> OnboardingStage.TRAINING_PROFILE
        }
    }

    /** No local trial grant, payment, API request or server entitlement is created here. */
    fun prepareAiProfile(): ProfileSubmission? =
        if (sessionUid != null && stage == OnboardingStage.REVIEW) OnboardingValidation.submission(draft) else null
}
