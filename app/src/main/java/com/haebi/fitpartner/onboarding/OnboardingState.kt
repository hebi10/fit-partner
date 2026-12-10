package com.haebi.fitpartner.onboarding

import java.math.BigDecimal
import java.time.ZoneId

enum class Goal(val wire: String) {
    FAT_LOSS("fat_loss"), MUSCLE_GAIN("muscle_gain"), FITNESS("fitness")
}

enum class Experience(val wire: String) {
    BEGINNER("beginner"), INTERMEDIATE("intermediate")
}

enum class Restriction(val wire: String) {
    SHOULDER("shoulder"), ELBOW("elbow"), WRIST("wrist"), HIP("hip"),
    KNEE("knee"), ANKLE("ankle"), LOWER_BACK("lower_back")
}

enum class OnboardingStage { WELCOME, AUTH_REQUIRED, CONSENT, BASIC_PROFILE, TRAINING_PROFILE, REVIEW }
enum class AccessMode { BLOCKED, LOCAL_ONLY, AI_ELIGIBLE }
enum class ValidationIssue {
    AGE_REQUIRED, TERMS_REQUIRED, PRIVACY_REQUIRED, HEALTH_CONSENT_REQUIRED,
    INVALID_HEIGHT, INVALID_WEIGHT, GOAL_REQUIRED, EXPERIENCE_REQUIRED,
    INVALID_VISIT_DAYS, EQUIPMENT_UNCONFIRMED, INVALID_EQUIPMENT, RESTRICTIONS_UNCONFIRMED,
    INVALID_TIMEZONE
}

/** Consent is provisional until verified and saved by the server in FP-04B/05B. */
data class ConsentDraft(
    val adultConfirmed: Boolean = false,
    val termsAccepted: Boolean = false,
    val privacyAccepted: Boolean = false,
    val healthDataAccepted: Boolean = false,
    val externalAiAccepted: Boolean = false,
    val version: String = "v1"
) {
    fun accessMode(): AccessMode = when {
        version != "v1" || !adultConfirmed || !termsAccepted || !privacyAccepted -> AccessMode.BLOCKED
        !healthDataAccepted || !externalAiAccepted -> AccessMode.LOCAL_ONLY
        else -> AccessMode.AI_ELIGIBLE
    }
}

/** Optional measurements are text until validated. No implicit zero or guessed default. */
data class BasicProfileDraft(
    val heightCm: String = "",
    val weightKg: String = "",
    val goal: Goal? = null
)

data class TrainingProfileDraft(
    val experience: Experience? = null,
    val weeklyDays: Int? = null,
    val equipmentIds: Set<String> = emptySet(),
    val equipmentConfirmed: Boolean = false,
    val restrictions: Set<Restriction> = emptySet(),
    val restrictionsConfirmed: Boolean = false
)

data class OnboardingDraft(
    val consent: ConsentDraft = ConsentDraft(),
    val basic: BasicProfileDraft = BasicProfileDraft(),
    val training: TrainingProfileDraft = TrainingProfileDraft(),
    val timezone: String = "Asia/Seoul"
)

/** Outbound profile fields only. UID and entitlement must never be client asserted. */
data class ProfileSubmission(
    val consentVersion: String,
    val adultConfirmed: Boolean,
    val termsAccepted: Boolean,
    val privacyAccepted: Boolean,
    val healthDataAccepted: Boolean,
    val externalAiAccepted: Boolean,
    val heightCm: String?,
    val weightKg: String?,
    val goal: String,
    val experience: String,
    val weeklyDays: Int,
    val equipmentIds: List<String>,
    val restrictions: List<String>,
    val timezone: String
)

object OnboardingValidation {
    private val measurementPattern = Regex("[0-9]{1,3}(?:[.][0-9]{1,2})?")
    private val equipmentPattern = Regex("[a-z][a-z0-9_]{0,47}")

    private fun measurement(value: String, min: String, max: String): BigDecimal? {
        val normalized = value.trim()
        if (normalized.isEmpty() || !measurementPattern.matches(normalized)) return null
        val number = normalized.toBigDecimalOrNull() ?: return null
        return number.takeIf { it >= BigDecimal(min) && it <= BigDecimal(max) }
    }

    fun consent(draft: ConsentDraft): Set<ValidationIssue> = buildSet {
        if (!draft.adultConfirmed) add(ValidationIssue.AGE_REQUIRED)
        if (!draft.termsAccepted || draft.version != "v1") add(ValidationIssue.TERMS_REQUIRED)
        if (!draft.privacyAccepted || draft.version != "v1") add(ValidationIssue.PRIVACY_REQUIRED)
    }

    fun basic(draft: BasicProfileDraft, healthConsent: Boolean): Set<ValidationIssue> = buildSet {
        if (!healthConsent && (draft.heightCm.isNotBlank() || draft.weightKg.isNotBlank())) {
            add(ValidationIssue.HEALTH_CONSENT_REQUIRED)
        }
        if (draft.heightCm.isNotBlank() && measurement(draft.heightCm, "80", "250") == null) add(ValidationIssue.INVALID_HEIGHT)
        if (draft.weightKg.isNotBlank() && measurement(draft.weightKg, "20", "500") == null) add(ValidationIssue.INVALID_WEIGHT)
        if (draft.goal == null) add(ValidationIssue.GOAL_REQUIRED)
    }

    fun training(draft: TrainingProfileDraft, healthConsent: Boolean): Set<ValidationIssue> = buildSet {
        if (draft.experience == null) add(ValidationIssue.EXPERIENCE_REQUIRED)
        if (draft.weeklyDays !in setOf(3, 4)) add(ValidationIssue.INVALID_VISIT_DAYS)
        if (!draft.equipmentConfirmed) add(ValidationIssue.EQUIPMENT_UNCONFIRMED)
        if (draft.equipmentIds.size > 100 || draft.equipmentIds.any { !equipmentPattern.matches(it) }) add(ValidationIssue.INVALID_EQUIPMENT)
        if (!draft.restrictionsConfirmed) add(ValidationIssue.RESTRICTIONS_UNCONFIRMED)
        if (!healthConsent && draft.restrictions.isNotEmpty()) add(ValidationIssue.HEALTH_CONSENT_REQUIRED)
    }

    fun all(draft: OnboardingDraft): Set<ValidationIssue> =
        consent(draft.consent) + basic(draft.basic, draft.consent.healthDataAccepted) +
            training(draft.training, draft.consent.healthDataAccepted) +
            if (runCatching { ZoneId.of(draft.timezone) }.isFailure) setOf(ValidationIssue.INVALID_TIMEZONE) else emptySet()

    fun submission(draft: OnboardingDraft): ProfileSubmission? {
        if (draft.consent.accessMode() != AccessMode.AI_ELIGIBLE) return null
        return profileSubmission(draft)
    }

    /** Non-AI profile save remains available when optional health or AI consent is declined. */
    fun profileSubmission(draft: OnboardingDraft): ProfileSubmission? {
        if (all(draft).isNotEmpty()) return null
        return ProfileSubmission(
            draft.consent.version, draft.consent.adultConfirmed, draft.consent.termsAccepted,
            draft.consent.privacyAccepted, draft.consent.healthDataAccepted, draft.consent.externalAiAccepted,
            measurement(draft.basic.heightCm, "80", "250")?.stripTrailingZeros()?.toPlainString(),
            measurement(draft.basic.weightKg, "20", "500")?.stripTrailingZeros()?.toPlainString(),
            requireNotNull(draft.basic.goal).wire, requireNotNull(draft.training.experience).wire,
            requireNotNull(draft.training.weeklyDays), draft.training.equipmentIds.sorted(),
            draft.training.restrictions.map { it.wire }.sorted(), draft.timezone
        )
    }
}
