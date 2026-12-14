package com.haebi.fitpartner.runtime

import com.haebi.fitpartner.onboarding.*
import org.json.JSONArray
import org.json.JSONObject

data class RemoteProfile(val revision:Long,val draft:OnboardingDraft?)
data class RuntimeAccountStatus(
    val registered:Boolean,
    val accountRevision:Long,
    val photoConsent:Boolean,
    val communityConsent:Boolean,
    val aiConsent:Boolean,
    val serviceState:String,
    val expiresAt:Long?,
    val serverNow:Long,
    val features:Set<String>,
    val profileRevision:Long,
    val challengeConsent:Boolean=false
)
data class AccountDeletionStatus(val state:String,val phase:String?,val requestedAt:Long?,val blocker:String){
    init{
        require(state in setOf("none","pending","review_required")&&blocker in setOf("none","settling","ai_reconciliation","photo_reconciliation","storage_unavailable","final_review"))
        if(state=="none")require(phase==null&&requestedAt==null&&blocker=="none")
        else{
            require(phase in setOf("records","activity","publications","interactions","photos","review")&&requestedAt!=null&&requestedAt>=0)
            require((state=="review_required")== (phase=="review"))
        }
    }
    val pending get()=state!="none"
}
interface RuntimeProfileGateway {
    suspend fun get(uid:String):RemoteProfile
    suspend fun save(uid:String,revision:Long,draft:OnboardingDraft):Long
    suspend fun status(uid:String):RuntimeAccountStatus
    suspend fun deletionStatus(uid:String):AccountDeletionStatus?=null
    suspend fun requestDeletion(uid:String,revision:Long):AccountDeletionStatus=error("Deletion unavailable")
    suspend fun advanceDeletion(uid:String):AccountDeletionStatus=error("Deletion unavailable")
}

object RuntimeProfileCodec {
    fun encode(draft:OnboardingDraft):JSONObject {
        val p=requireNotNull(OnboardingValidation.profileSubmission(draft))
        return JSONObject().put("consentVersion",p.consentVersion).put("adultConfirmed",p.adultConfirmed)
            .put("termsAccepted",p.termsAccepted).put("privacyAccepted",p.privacyAccepted)
            .put("healthDataAccepted",p.healthDataAccepted).put("externalAiAccepted",p.externalAiAccepted)
            .put("heightCm",p.heightCm?:JSONObject.NULL).put("weightKg",p.weightKg?:JSONObject.NULL)
            .put("goal",p.goal).put("experience",p.experience).put("weeklyDays",p.weeklyDays)
            .put("equipmentIds",JSONArray(p.equipmentIds)).put("restrictions",JSONArray(p.restrictions)).put("timezone",p.timezone)
    }
    private fun strings(a:JSONArray):List<String> = (0 until a.length()).map { a.getString(it) }.also { require(it.size==it.distinct().size) }
    fun decode(p:JSONObject):OnboardingDraft {
        val draft=OnboardingDraft(
            ConsentDraft(p.getBoolean("adultConfirmed"),p.getBoolean("termsAccepted"),p.getBoolean("privacyAccepted"),p.getBoolean("healthDataAccepted"),p.getBoolean("externalAiAccepted"),p.getString("consentVersion")),
            BasicProfileDraft(if(p.isNull("heightCm"))"" else p.getString("heightCm"),if(p.isNull("weightKg"))"" else p.getString("weightKg"),
                Goal.entries.single{it.wire==p.getString("goal")}),
            TrainingProfileDraft(Experience.entries.single{it.wire==p.getString("experience")},p.getInt("weeklyDays"),strings(p.getJSONArray("equipmentIds")).toSet(),true,
                strings(p.getJSONArray("restrictions")).map { code->Restriction.entries.single{it.wire==code} }.toSet(),true),p.getString("timezone"))
        require(OnboardingValidation.all(draft).isEmpty())
        return draft
    }
}

class RuntimeProfileClient(private val transport:RuntimeTransport):RuntimeProfileGateway {
    private fun deletion(j:JSONObject):AccountDeletionStatus{
        require(j.keys().asSequence().toSet()==setOf("state","phase","requestedAt","blocker"))
        val phase=if(j.isNull("phase"))null else j.get("phase") as? String?:error("Invalid phase")
        val at=if(j.isNull("requestedAt"))null else when(val value=j.get("requestedAt")){is Int->value.toLong();is Long->value;else->error("Invalid date")}
        return AccountDeletionStatus(j.get("state") as? String?:error("Invalid state"),phase,at,j.get("blocker") as? String?:error("Invalid blocker"))
    }
    override suspend fun deletionStatus(uid:String):AccountDeletionStatus?{
        val j=try{transport.call(uid,RuntimeRoute.PRIVACY_STATUS,JSONObject())}
        catch(e:RuntimeRequestException){if(e.status in setOf(404,503))return null;throw e}
        return deletion(j)
    }
    override suspend fun requestDeletion(uid:String,revision:Long):AccountDeletionStatus{
        require(revision in 1..1_000_000_000_000L)
        return deletion(transport.call(uid,RuntimeRoute.PRIVACY_REQUEST,JSONObject()
            .put("expectedRevision",revision).put("confirmation","DELETE_ACCOUNT"))).also{require(it.pending)}
    }
    override suspend fun advanceDeletion(uid:String):AccountDeletionStatus=
        deletion(transport.call(uid,RuntimeRoute.PRIVACY_ADVANCE,JSONObject())).also{require(it.pending)}
    override suspend fun get(uid:String):RemoteProfile {
        val value=transport.call(uid,RuntimeRoute.PROFILE_GET)
        val revision=value.getLong("revision")
        require(revision in 0..1_000_000_000_000L)
        val draft=if(value.isNull("profile"))null else RuntimeProfileCodec.decode(value.getJSONObject("profile"))
        require((revision==0L)==(draft==null))
        return RemoteProfile(revision,draft)
    }
    override suspend fun save(uid:String,revision:Long,draft:OnboardingDraft):Long{
        require(revision in 0 until 1_000_000_000_000L)
        val value=transport.call(uid,RuntimeRoute.PROFILE_SAVE,JSONObject().put("expectedRevision",revision).put("profile",RuntimeProfileCodec.encode(draft)))
        val next=value.getLong("revision")
        require(next==revision+1 && value.getBoolean("aiConsent")== (draft.consent.accessMode()==AccessMode.AI_ELIGIBLE))
        return next
    }
    override suspend fun status(uid:String):RuntimeAccountStatus{
        val v=transport.call(uid,RuntimeRoute.ACCOUNT_STATUS)
        val features=v.getJSONObject("features")
        val known=setOf("profile","reportSelection","billingRefresh","privateMedia","mediaPublication","mealPhoto")
        val status=RuntimeAccountStatus(v.getBoolean("registered"),v.getLong("accountRevision"),v.getBoolean("photoConsent"),v.getBoolean("communityConsent"),
            v.getBoolean("aiConsent"),v.getString("serviceState"),if(v.isNull("expiresAt"))null else v.getLong("expiresAt"),v.getLong("serverNow"),
            known.filter{features.getBoolean(it)}.toSet()+setOf("planGeneration","mealText","billingPurchase","recordSync","recordSyncV2","workoutChallenge","accountDeletion").filter{features.opt(it)==true},v.getLong("profileRevision"),v.opt("challengeConsent")==true)
        require(status.profileRevision in 0..1_000_000_000_000L && status.accountRevision in 0..1_000_000_000_000L && status.serverNow>=0 && (!status.registered || status.accountRevision>0))
        require(status.serviceState in setOf("profile_required","consent_required","trial_active","trial_expired","trial_not_started","paid_active","paid_grace","paid_canceled","pending","paused","hold","expired","pending_canceled","revoked","verification_required","acknowledgement_required"))
        return status
    }
}
