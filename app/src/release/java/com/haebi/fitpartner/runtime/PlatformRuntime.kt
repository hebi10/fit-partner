package com.haebi.fitpartner.runtime
import com.haebi.fitpartner.BuildConfig
import com.haebi.fitpartner.onboarding.AuthGateway

object PlatformRuntime {
    fun recordSync(auth:AuthGateway):com.haebi.fitpartner.records.RuntimeRecordSyncClient? =
        if(!auth.available || !auth.production) null
        else com.haebi.fitpartner.records.RuntimeRecordSyncClient(RuntimeHttpsClient(BuildConfig.FP_API_ORIGIN,auth::runtimeCredentials,auth::currentUid))
    fun community(auth:AuthGateway):com.haebi.fitpartner.community.RuntimeCommunityClient? =
        if(!auth.available || !auth.production) null
        else com.haebi.fitpartner.community.RuntimeCommunityClient(RuntimeHttpsClient(BuildConfig.FP_API_ORIGIN,auth::runtimeCredentials,auth::currentUid))
    fun photos(auth:AuthGateway):com.haebi.fitpartner.photos.RuntimePhotoClient? =
        if(!auth.available || !auth.production) null
        else com.haebi.fitpartner.photos.RuntimePhotoClient(RuntimeHttpsClient(BuildConfig.FP_API_ORIGIN,auth::runtimeCredentials,auth::currentUid))
    fun nutrition(auth:AuthGateway):RuntimeNutritionClient? =
        if(!auth.available || !auth.production) null
        else RuntimeNutritionClient(RuntimeHttpsClient(BuildConfig.FP_API_ORIGIN,auth::runtimeCredentials,auth::currentUid))
    fun plans(auth:AuthGateway):RuntimePlanClient? =
        if(!auth.available || !auth.production) null
        else RuntimePlanClient(RuntimeHttpsClient(BuildConfig.FP_API_ORIGIN,auth::runtimeCredentials,auth::currentUid))
    fun profiles(auth:AuthGateway):RuntimeProfileGateway? =
        if(!auth.available || !auth.production) null
        else RuntimeProfileClient(RuntimeHttpsClient(BuildConfig.FP_API_ORIGIN,auth::runtimeCredentials,auth::currentUid))
}
