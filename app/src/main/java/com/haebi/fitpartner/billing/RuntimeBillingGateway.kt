package com.haebi.fitpartner.billing

import android.app.Activity

data class BillingOfferView(val price:MonthlyPrice,val purchaseAllowed:Boolean)
enum class BillingOutcome{
    VERIFIED, PENDING, ACK_REQUIRED, CANCELED, NO_PURCHASE, OWNED, PRICE_CHANGED,
    NOT_ALLOWED, ACCOUNT_MISMATCH, UNAVAILABLE, RECHECK
}

/** SDK and server state are not entitlement grants. Refresh account status after verification. */
interface RuntimeBillingGateway{
    suspend fun offer(uid:String):BillingOfferView?
    suspend fun purchase(activity:Activity,uid:String,expected:MonthlyPrice,stillCurrent:()->Boolean):BillingOutcome
    suspend fun restore(uid:String,stillCurrent:()->Boolean):BillingOutcome
}
