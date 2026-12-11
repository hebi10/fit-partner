package com.haebi.fitpartner.billing

import android.content.Context
import com.haebi.fitpartner.BuildConfig
import com.haebi.fitpartner.onboarding.AuthGateway
import com.haebi.fitpartner.runtime.RuntimeHttpsClient

object PlatformBilling{
    fun create(context:Context,auth:AuthGateway):RuntimeBillingGateway? =
        if(!BuildConfig.FP_PLAY_BILLING_ENABLED||!BuildConfig.FP_RUNTIME_ENABLED||!auth.production||!auth.available) null
        else PlayRuntimeBilling(context.applicationContext,RuntimeBillingClient(
            RuntimeHttpsClient(BuildConfig.FP_API_ORIGIN,auth::runtimeCredentials,auth::currentUid)),auth::currentUid)
}
