package com.haebi.fitpartner.billing

import com.haebi.fitpartner.runtime.RuntimeRoute
import com.haebi.fitpartner.runtime.RuntimeTransport
import org.json.JSONObject

internal class ReviewedBillingConfig(val packageName:String,val productId:String,val basePlanId:String,
    val accountDigest:String,val purchaseAllowed:Boolean){
    init{
        require(packageName=="com.haebi.fitpartner")
        require(productId.matches(Regex("[a-z0-9._]{1,100}"))&&basePlanId.matches(Regex("[a-z0-9-]{1,63}")))
        require(accountDigest.matches(Regex("[a-f0-9]{64}")))
    }
    override fun toString()="ReviewedBillingConfig(redacted)"
}
internal class RuntimeBillingClient(private val transport:RuntimeTransport){
    suspend fun config(uid:String):ReviewedBillingConfig{
        val j=transport.call(uid,RuntimeRoute.BILLING_CONFIG)
        require(j.keys().asSequence().toSet()==setOf("packageName","productId","basePlanId","accountDigest","purchaseAllowed"))
        return ReviewedBillingConfig(j.getString("packageName"),j.getString("productId"),j.getString("basePlanId"),
            j.getString("accountDigest"),j.get("purchaseAllowed") as? Boolean?:error("Invalid billing configuration"))
    }
    suspend fun refresh(uid:String,token:String):BillingOutcome{
        require(token.length in 16..4096&&token.matches(Regex("[A-Za-z0-9._~:+/\\-]+")))
        val j=transport.call(uid,RuntimeRoute.BILLING_REFRESH,JSONObject().put("purchaseToken",token))
        require(j.keys().asSequence().all{it in setOf("state","verifiedUntil","replacementPending","replay")})
        val state=j.get("state") as? String?:error("Invalid billing state")
        return when(state){
            "paid_active","paid_grace","paid_canceled"->if(j.opt("replacementPending")==true)BillingOutcome.RECHECK
                else BillingOutcome.VERIFIED
            "pending"->BillingOutcome.PENDING
            "acknowledgement_required"->BillingOutcome.ACK_REQUIRED
            "paused","hold","expired","pending_canceled","revoked","verification_required"->BillingOutcome.RECHECK
            else->error("Unknown billing state")
        }
    }
}
