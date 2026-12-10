package com.haebi.fitpartner.runtime
import com.haebi.fitpartner.BuildConfig
import com.haebi.fitpartner.onboarding.AuthGateway

object PlatformRuntime {
    fun profiles(auth:AuthGateway):RuntimeProfileGateway? =
        if(!auth.available || !auth.production) null
        else RuntimeProfileClient(RuntimeHttpsClient(BuildConfig.FP_API_ORIGIN,auth::runtimeCredentials,auth::currentUid))
}
