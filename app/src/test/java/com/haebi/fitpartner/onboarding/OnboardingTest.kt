package com.haebi.fitpartner.onboarding

import org.junit.Assert.*
import org.junit.Test

class OnboardingTest {
    private val accepted = ConsentDraft(true, true, true, true, true)
    private val basic = BasicProfileDraft("175.00", "72.50", Goal.FITNESS)
    private val training = TrainingProfileDraft(Experience.BEGINNER, 3, setOf("dumbbell", "bench"), true, emptySet(), true)
    private fun reviewed(): OnboardingCoordinator = OnboardingCoordinator().apply {
        begin()
        onVerifiedSession("fixture-user")
        updateConsent(accepted)
        assertTrue(next().isEmpty())
        updateBasic(basic)
        assertTrue(next().isEmpty())
        updateTraining(training)
        assertTrue(next().isEmpty())
    }

    @Test fun authenticationAndAdultConsentAreMandatory() {
        val c = OnboardingCoordinator()
        c.begin()
        assertEquals(OnboardingStage.AUTH_REQUIRED, c.stage)
        assertNull(c.prepareAiProfile())
        c.onVerifiedSession("fixture-user")
        assertTrue(c.next().contains(ValidationIssue.AGE_REQUIRED))
        c.updateConsent(accepted.copy(adultConfirmed = false))
        assertEquals(AccessMode.BLOCKED, c.draft.consent.accessMode())
        assertTrue(c.next().contains(ValidationIssue.AGE_REQUIRED))
    }

    @Test fun declinedAiOrHealthConsentNeverGrantsAi() {
        for (consent in listOf(accepted.copy(externalAiAccepted=false), accepted.copy(healthDataAccepted=false))) {
            val c = reviewed()
            c.updateConsent(consent)
            assertEquals(AccessMode.LOCAL_ONLY, c.draft.consent.accessMode())
            c.next(); c.next()
            c.updateTraining(training)
            c.next()
            assertNull(c.prepareAiProfile())
        }
    }

    @Test fun measurementsAreOptionalButNeverCoercedToZero() {
        assertTrue(OnboardingValidation.basic(BasicProfileDraft(goal=Goal.FITNESS), true).isEmpty())
        for (v in listOf("NaN", "1e2", "-1", "0", "999", "170,5", "  ")) {
            if (v.isNotBlank()) assertTrue(OnboardingValidation.basic(basic.copy(heightCm=v), true).contains(ValidationIssue.INVALID_HEIGHT))
        }
        assertTrue(OnboardingValidation.basic(basic.copy(weightKg="10"), true).contains(ValidationIssue.INVALID_WEIGHT))
        assertTrue(OnboardingValidation.basic(basic, false).contains(ValidationIssue.HEALTH_CONSENT_REQUIRED))
    }

    @Test fun equipmentAndRestrictionsRequireExplicitConfirmation() {
        assertTrue(OnboardingValidation.training(TrainingProfileDraft(), true).containsAll(setOf(
            ValidationIssue.EXPERIENCE_REQUIRED, ValidationIssue.INVALID_VISIT_DAYS,
            ValidationIssue.EQUIPMENT_UNCONFIRMED, ValidationIssue.RESTRICTIONS_UNCONFIRMED
        )))
        assertTrue(OnboardingValidation.training(training.copy(equipmentIds=emptySet()), true).isEmpty())
        assertTrue(OnboardingValidation.training(training.copy(equipmentIds=setOf("../x")), true).contains(ValidationIssue.INVALID_EQUIPMENT))
        assertTrue(OnboardingValidation.training(training.copy(weeklyDays=5), true).contains(ValidationIssue.INVALID_VISIT_DAYS))
    }

    @Test fun reviewProducesOnlyValidatedProfile() {
        val c=reviewed()
        val p=requireNotNull(c.prepareAiProfile())
        assertEquals(OnboardingStage.REVIEW,c.stage)
        assertEquals("175",p.heightCm)
        assertEquals("72.5",p.weightKg)
        assertEquals("fitness",p.goal)
        assertEquals(3,p.weeklyDays)
        assertEquals(listOf("bench","dumbbell"),p.equipmentIds)
        assertEquals("Asia/Seoul",p.timezone)
        c.setTimezone("not/a-zone")
        assertNull(c.prepareAiProfile())
    }

    @Test fun accountChangeAndSignoutClearSensitiveDraft() {
        val c=reviewed()
        c.onVerifiedSession("another-fixture")
        assertEquals(OnboardingDraft(),c.draft)
        assertEquals(OnboardingStage.CONSENT,c.stage)
        assertNull(c.prepareAiProfile())
        c.updateConsent(accepted)
        c.updateBasic(basic)
        c.signOut()
        assertEquals(OnboardingDraft(),c.draft)
        assertEquals(OnboardingStage.AUTH_REQUIRED,c.stage)
    }

    @Test fun healthConsentRevocationClearsMeasurementsAndRestrictions() {
        val c=reviewed()
        c.updateTraining(training.copy(restrictions=setOf(Restriction.KNEE)))
        c.updateConsent(accepted.copy(healthDataAccepted=false))
        assertEquals("",c.draft.basic.heightCm)
        assertEquals("",c.draft.basic.weightKg)
        assertTrue(c.draft.training.restrictions.isEmpty())
        assertFalse(c.draft.training.restrictionsConfirmed)
        assertNull(c.prepareAiProfile())
    }

    @Test fun changingReviewedProfileRequiresReviewAgain() {
        val c=reviewed()
        c.updateTraining(training.copy(weeklyDays=4))
        assertEquals(OnboardingStage.TRAINING_PROFILE,c.stage)
        assertNull(c.prepareAiProfile())
        assertTrue(c.next().isEmpty())
        assertEquals(4,requireNotNull(c.prepareAiProfile()).weeklyDays)
        c.back()
        assertNull(c.prepareAiProfile())
    }
}
