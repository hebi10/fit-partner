package com.haebi.fitpartner.billing

import android.app.Activity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.haebi.fitpartner.records.RuntimeRecordAccess
import com.haebi.fitpartner.runtime.RuntimeAccountStatus
import com.haebi.fitpartner.ui.theme.FitPartnerTheme
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.atomic.AtomicInteger

@RunWith(AndroidJUnit4::class)
class RuntimeBillingControlsTest{
    @get:Rule val compose=createComposeRule()
    @Test fun fakeGatewayNeedsExplicitConfirmationAndRestoreNeverPurchases(){
        val uid="fixture-billing-ui"
        val access=RuntimeRecordAccess(uid,{uid},{true})
        val account=RuntimeAccountStatus(true,1,false,false,true,"trial_expired",null,1000,
            setOf("billingRefresh","billingPurchase"),1)
        val price=MonthlyPrice("₩9,900","KRW",9900000000L)
        val purchase=AtomicInteger();val restore=AtomicInteger();val refresh=AtomicInteger()
        val gateway=object:RuntimeBillingGateway{
            override suspend fun offer(uid:String)=BillingOfferView(price,true)
            override suspend fun purchase(activity:Activity,uid:String,expected:MonthlyPrice,stillCurrent:()->Boolean):BillingOutcome{
                assertTrue(stillCurrent());assertEquals(price,expected);purchase.incrementAndGet()
                return BillingOutcome.CANCELED
            }
            override suspend fun restore(uid:String,stillCurrent:()->Boolean):BillingOutcome{
                assertTrue(stillCurrent());restore.incrementAndGet()
                return BillingOutcome.VERIFIED
            }
        }
        compose.setContent{FitPartnerTheme{Surface(Modifier.fillMaxSize()){
            Column(Modifier.verticalScroll(rememberScrollState())){
                RuntimeBillingControls(account,access,gateway,false,{refresh.incrementAndGet()})
            }
        }}}
        fun ready(tag:String){compose.waitUntil(15000){compose.onAllNodes(hasTestTag(tag) and isEnabled()).fetchSemanticsNodes().isNotEmpty()}}
        fun tap(tag:String){ready(tag);compose.onNodeWithTag(tag).performScrollTo().performClick()}
        compose.onNodeWithTag("runtime_billing_buy").assertIsNotEnabled()
        tap("runtime_billing_offer")
        ready("runtime_billing_buy")
        tap("runtime_billing_buy")
        assertEquals(0,purchase.get())
        ready("runtime_billing_confirm")
        compose.onNodeWithTag("runtime_billing_confirm").performClick()
        ready("runtime_billing_restore")
        assertEquals(1,purchase.get());assertEquals(0,refresh.get())
        tap("runtime_billing_restore")
        compose.waitUntil(15000){refresh.get()==1}
        assertEquals(1,purchase.get());assertEquals(1,restore.get())
    }
}
