package com.haebi.fitpartner.runtime
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.haebi.fitpartner.onboarding.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RuntimeProfileCodecTest{
    @Test fun optionalConsentAndProfileRoundtrip(){
        val draft=OnboardingDraft(ConsentDraft(true,true,true,false,false),BasicProfileDraft(goal=Goal.FITNESS),
            TrainingProfileDraft(Experience.BEGINNER,4,setOf("bench"),true,emptySet(),true))
        val json=RuntimeProfileCodec.encode(draft)
        assertTrue(json.isNull("heightCm"));assertTrue(json.isNull("weightKg"))
        assertFalse(json.has("uid"));assertFalse(json.has("entitlement"))
        assertEquals(draft,RuntimeProfileCodec.decode(json))
    }
}
