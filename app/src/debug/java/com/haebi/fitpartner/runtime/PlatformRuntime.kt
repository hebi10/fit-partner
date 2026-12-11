package com.haebi.fitpartner.runtime
import com.haebi.fitpartner.onboarding.AuthGateway
object PlatformRuntime {
    @Suppress("UNUSED_PARAMETER")
    fun recordSync(auth:AuthGateway):com.haebi.fitpartner.records.RuntimeRecordSyncClient?=null
    @Suppress("UNUSED_PARAMETER")
    fun community(auth:AuthGateway):com.haebi.fitpartner.community.RuntimeCommunityClient?=null
    @Suppress("UNUSED_PARAMETER")
    fun photos(auth:AuthGateway):com.haebi.fitpartner.photos.RuntimePhotoClient?=null
    @Suppress("UNUSED_PARAMETER")
    fun profiles(auth:AuthGateway):RuntimeProfileGateway?=null
    @Suppress("UNUSED_PARAMETER")
    fun plans(auth:AuthGateway):RuntimePlanClient?=null
    @Suppress("UNUSED_PARAMETER")
    fun nutrition(auth:AuthGateway):RuntimeNutritionClient?=null
}
