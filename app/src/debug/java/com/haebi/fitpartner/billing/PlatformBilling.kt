package com.haebi.fitpartner.billing

import android.content.Context
import com.haebi.fitpartner.onboarding.AuthGateway

object PlatformBilling{
    @Suppress("UNUSED_PARAMETER")
    fun create(context:Context,auth:AuthGateway):RuntimeBillingGateway?=null
}
