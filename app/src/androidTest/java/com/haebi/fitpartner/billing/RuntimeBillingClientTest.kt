package com.haebi.fitpartner.billing

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.haebi.fitpartner.runtime.*
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RuntimeBillingClientTest{
    @Test fun strictConfigAndServerOnlyRefresh()=runBlocking{
        var wrong=false
        var state="paid_active"
        val remote=RuntimeBillingClient(object:RuntimeTransport{
            override suspend fun call(uid:String,route:RuntimeRoute,body:JSONObject?):JSONObject{
                assertEquals("fixture-owner",uid)
                return when(route){
                    RuntimeRoute.BILLING_CONFIG->{
                        assertNull(body)
                        JSONObject().put("packageName",if(wrong)"other" else "com.haebi.fitpartner")
                            .put("productId","fixture_monthly").put("basePlanId","monthly")
                            .put("accountDigest","a".repeat(64)).put("purchaseAllowed",true)
                    }
                    RuntimeRoute.BILLING_REFRESH->{
                        val input=requireNotNull(body)
                        assertEquals(setOf("purchaseToken"),input.keys().asSequence().toSet())
                        assertEquals("fixture_purchase_reference",input.getString("purchaseToken"))
                        JSONObject().put("state",state).put("verifiedUntil",JSONObject.NULL)
                    }
                    else->error("Unexpected route")
                }
            }
        })
        val config=remote.config("fixture-owner")
        assertTrue(config.purchaseAllowed);assertFalse(config.toString().contains(config.accountDigest))
        assertEquals(BillingOutcome.VERIFIED,remote.refresh("fixture-owner","fixture_purchase_reference"))
        state="pending";assertEquals(BillingOutcome.PENDING,remote.refresh("fixture-owner","fixture_purchase_reference"))
        state="acknowledgement_required";assertEquals(BillingOutcome.ACK_REQUIRED,remote.refresh("fixture-owner","fixture_purchase_reference"))
        state="invented";assertFalse(runCatching{remote.refresh("fixture-owner","fixture_purchase_reference")}.isSuccess)
        wrong=true;assertFalse(runCatching{remote.config("fixture-owner")}.isSuccess)
        assertFalse(runCatching{remote.refresh("fixture-owner","bad")}.isSuccess)
        Unit
    }
}
