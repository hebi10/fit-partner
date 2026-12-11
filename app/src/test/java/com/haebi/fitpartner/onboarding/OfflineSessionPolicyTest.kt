package com.haebi.fitpartner.onboarding

import org.junit.Assert.*
import org.junit.Test

class OfflineSessionPolicyTest{
    private val profile=OnboardingDraft(ConsentDraft(true,true,true,true,true),BasicProfileDraft(goal=Goal.FITNESS),
        TrainingProfileDraft(Experience.BEGINNER,3,emptySet(),true,emptySet(),true),"Asia/Seoul")
    @Test fun localOnlyAccessIsBoundedBySameBootMonotonicTime(){
        val saved=OfflineSessionSnapshot(profile,3,2,10000,OfflineClockReading(7,100))
        assertEquals(86400000L,saved.remaining(OfflineClockReading(7,100)))
        assertEquals(1L,saved.remaining(OfflineClockReading(7,86400099)))
        assertEquals(0L,saved.remaining(OfflineClockReading(7,86400100)))
        assertEquals(0L,saved.remaining(OfflineClockReading(8,100)))
        assertEquals(0L,saved.remaining(OfflineClockReading(7,99)))
        val account=saved.localAccount()
        assertTrue(account.registered);assertEquals(2L,account.profileRevision)
        assertTrue(account.features.isEmpty());assertFalse(account.aiConsent);assertFalse(account.photoConsent)
        assertFalse(account.communityConsent);assertNull(account.expiresAt)
        assertEquals("verification_required",account.serviceState)
        assertFalse(runCatching{OfflineSessionSnapshot(profile,3,2,10000,OfflineClockReading(-1,100))}.isSuccess)
        assertFalse(runCatching{OfflineSessionSnapshot(profile.copy(consent=profile.consent.copy(healthDataAccepted=false)),3,2,10000,OfflineClockReading(7,100))}.isSuccess)
    }
}
