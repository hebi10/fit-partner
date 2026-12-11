package com.haebi.fitpartner.photos

import com.haebi.fitpartner.runtime.RuntimeAccountStatus
import org.junit.Assert.*
import org.junit.Test

class RuntimePhotoPolicyTest{
    private fun account(state:String,photo:Boolean=true,ai:Boolean=true,features:Set<String> = setOf("privateMedia","mealPhoto"))=
        RuntimeAccountStatus(true,1,photo,false,ai,state,null,1000,features,1)
    @Test fun privateReadIndependentFromPaidAccessAndAiRequiresPaidConsent(){
        for(state in listOf("trial_active","trial_expired","expired","paid_active"))assertTrue(photoReadAllowed(account(state)))
        for(state in listOf("paid_active","paid_grace","paid_canceled"))assertTrue(mealPhotoAllowed(account(state)))
        for(state in listOf("trial_active","trial_expired","expired","pending","hold","verification_required"))
            assertFalse(mealPhotoAllowed(account(state)))
        assertFalse(photoReadAllowed(account("paid_active",photo=false)))
        assertFalse(mealPhotoAllowed(account("paid_active",ai=false)))
        assertFalse(mealPhotoAllowed(account("paid_active",features=setOf("privateMedia"))))
    }
}
