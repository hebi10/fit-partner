package com.haebi.fitpartner.runtime
import com.haebi.fitpartner.onboarding.*
import org.junit.Assert.*
import org.junit.Test
class RuntimeEndpointTest{
    @Test fun onlyConfiguredHttpsOrigin(){
        assertEquals("/v1/profile",RuntimeEndpoint.origin("https://api.example.com").resolve("/v1/profile").path)
        for(s in listOf("http://api.example.com","https://user@api.example.com","https://api.example.com/other","https://api.example.com?x=1","https://api.example.com:8080","https://127.0.0.1")){
            assertTrue(runCatching{RuntimeEndpoint.origin(s)}.isFailure)
        }
    }
    @Test fun optionalConsentDoesNotBlockNonAiProfile(){
        val draft=OnboardingDraft(ConsentDraft(true,true,true,false,false),BasicProfileDraft(goal=Goal.FITNESS),
            TrainingProfileDraft(Experience.BEGINNER,3,emptySet(),true,emptySet(),true))
        val p=requireNotNull(OnboardingValidation.profileSubmission(draft))
        assertFalse(p.healthDataAccepted);assertNull(p.heightCm);assertNull(OnboardingValidation.submission(draft))
        assertFalse(p.externalAiAccepted)
    }
}
