package com.haebi.fitpartner.billing

import com.haebi.fitpartner.runtime.RuntimeAccountStatus
import org.junit.Assert.*
import org.junit.Test

class RuntimeBillingPolicyTest{
    private val offer=BillingOfferView(MonthlyPrice("₩9,900","KRW",9900000000L),true)
    private fun account(state:String,consent:Boolean=true,features:Set<String> = setOf("billingRefresh","billingPurchase"))=
        RuntimeAccountStatus(true,1,false,false,consent,state,null,1000,features,1)
    @Test fun newPurchaseRequiresExpiredTrialOrTerminalPaidStateAndExplicitGates(){
        for(state in listOf("trial_expired","expired","revoked","pending_canceled"))assertTrue(canBuy(account(state),offer))
        for(state in listOf("trial_not_started","trial_active","paid_active","paid_grace","paid_canceled","pending","hold","paused","verification_required","acknowledgement_required"))
            assertFalse(canBuy(account(state),offer))
        assertFalse(canBuy(account("trial_expired",false),offer))
        assertFalse(canBuy(account("trial_expired",features=setOf("billingRefresh")),offer))
        assertFalse(canBuy(account("trial_expired"),offer.copy(purchaseAllowed=false)))
        assertFalse(canBuy(account("trial_expired"),null))
    }
}
