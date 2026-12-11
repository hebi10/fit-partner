package com.haebi.fitpartner.community

import com.haebi.fitpartner.runtime.RuntimeAccountStatus
import org.junit.Assert.*
import org.junit.Test

class RuntimeCommunityPolicyTest{
    @Test fun explicitCommunityConsentIndependentOfAiAndPhotoConsent(){
        val a=RuntimeAccountStatus(true,1,false,true,false,"trial_expired",null,1000,setOf("mediaPublication"),1)
        assertTrue(canReadCommunity(a));assertFalse(canReadCommunity(a.copy(communityConsent=false)))
        assertFalse(canReadCommunity(a.copy(features=emptySet())));assertFalse(canReadCommunity(a.copy(registered=false)))
    }
    @Test fun boundedCaptionAndNoControlCharacters(){
        assertTrue(validCaption("합성 운동 완료",false));assertTrue(validCaption("",true))
        for(v in listOf(""," ","a".repeat(301),"a\nb","a\u202eb","a\u0000b"))assertFalse(validCaption(v,false))
    }
}
