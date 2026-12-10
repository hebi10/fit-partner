package com.haebi.fitpartner.onboarding

import java.security.MessageDigest
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.haebi.fitpartner.runtime.RuntimeAccountStatus
import com.haebi.fitpartner.runtime.RuntimeProfileGateway
import com.haebi.fitpartner.records.RuntimeRecordAccess
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

data class OnboardingUiState(
    val stage: OnboardingStage = OnboardingStage.WELCOME,
    val draft: OnboardingDraft = OnboardingDraft(),
    val issues: Set<ValidationIssue> = emptySet(),
    val authenticating: Boolean = false,
    val authError: Boolean = false,
    val reviewed: Boolean = false,
    val fixturePhotoOwner: String? = null,
    val saving:Boolean=false,
    val serverError:Boolean=false,
    val runtimeHome:Boolean=false,
    val runtimeAccount:RuntimeAccountStatus?=null
){
    val busy get()=authenticating||saving
}

class OnboardingViewModel(private val auth: AuthGateway,private val remote:RuntimeProfileGateway?=null) : ViewModel() {
    private val coordinator = OnboardingCoordinator()
    @Volatile private var verifiedUid:String?=null
    private var revision:Long?=null
    private val mutable = MutableStateFlow(OnboardingUiState())
    val state = mutable.asStateFlow()
    val authAvailable get() = auth.available && (!auth.production||remote!=null)
    val productionMode get()=auth.production
    val termsUrl get()=auth.termsUrl
    val privacyUrl get()=auth.privacyUrl

    private fun publish(issues: Set<ValidationIssue> = emptySet(), reviewed: Boolean = false, account:RuntimeAccountStatus?=null) {
        val consent=coordinator.draft.consent
        val owner=verifiedUid?.takeIf{!auth.production&&reviewed&&coordinator.stage==OnboardingStage.REVIEW&&consent.adultConfirmed&&consent.healthDataAccepted}?.let{uid->
            "fixture-photo-"+MessageDigest.getInstance("SHA-256").digest(uid.toByteArray(Charsets.UTF_8)).joinToString(""){"%02x".format(it.toInt() and 255)}
        }
        mutable.value = OnboardingUiState(coordinator.stage, coordinator.draft, issues, reviewed = reviewed, fixturePhotoOwner=owner,
            runtimeHome=account?.registered==true,runtimeAccount=account)
    }
    private fun checkSession(uid:String){check(verifiedUid==uid && (!auth.production||auth.currentUid()==uid))}
    private suspend fun load(uid:String,gateway:RuntimeProfileGateway){
        val profile=gateway.get(uid);checkSession(uid)
        val account=gateway.status(uid);checkSession(uid)
        check(account.registered==(profile.draft!=null)&&account.profileRevision==profile.revision)
        check(account.aiConsent==(profile.draft?.consent?.accessMode()==AccessMode.AI_ELIGIBLE))
        revision=profile.revision
        if(profile.draft!=null){
            coordinator.restoreServerProfile(profile.draft)
            publish(reviewed=true,account=account)
        }else{
            coordinator.editServerProfile()
            publish()
        }
    }
    fun next() {
        if (mutable.value.busy) return
        publish(coordinator.next())
    }
    fun back() {
        if (mutable.value.busy) return
        if(auth.production&&coordinator.stage==OnboardingStage.CONSENT){signOut();return}
        coordinator.back()
        publish()
    }
    fun authenticate(email: String, password: String, register: Boolean) {
        if (!authAvailable || coordinator.stage != OnboardingStage.AUTH_REQUIRED || mutable.value.busy) return
        if (email.isBlank() || password.length !in 8..128) {
            mutable.value = mutable.value.copy(authError = true); return
        }
        mutable.value = mutable.value.copy(authenticating = true, authError = false)
        viewModelScope.launch {
            try {
                val uid=auth.authenticate(email.trim(), password, register)
                coordinator.onVerifiedSession(uid)
                verifiedUid=uid
                revision=null
                if(remote!=null)load(uid,remote) else publish()
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) {
                verifiedUid=null;revision=null
                auth.signOut()
                coordinator.signOut()
                publish()
                mutable.value = mutable.value.copy(authError = true)
            }
        }
    }
    fun consent(value: ConsentDraft) { if(!mutable.value.busy){coordinator.updateConsent(value); publish()} }
    fun basic(value: BasicProfileDraft) { if(!mutable.value.busy){coordinator.updateBasic(value); publish()} }
    fun training(value: TrainingProfileDraft) { if(!mutable.value.busy){coordinator.updateTraining(value); publish()} }
    fun review() {
        if (coordinator.stage != OnboardingStage.REVIEW || mutable.value.busy) return
        val issues = OnboardingValidation.all(coordinator.draft)
        if(remote==null){publish(issues, reviewed = issues.isEmpty());return}
        if(issues.isNotEmpty()){publish(issues);return}
        val uid=verifiedUid?:return
        val expected=revision
        // A failed write may have committed. Force an authoritative reload, not a blind overwrite.
        if(expected==null){mutable.value=mutable.value.copy(serverError=true);return}
        val draft=coordinator.draft
        mutable.value=mutable.value.copy(saving=true,serverError=false)
        viewModelScope.launch{
            try{
                checkSession(uid)
                val saved=remote.save(uid,expected,draft)
                checkSession(uid)
                check(saved==expected+1)
                load(uid,remote)
            }catch(e:CancellationException){throw e}
            catch(_:Exception){
                revision=null
                mutable.value=mutable.value.copy(saving=false,serverError=true,runtimeHome=false,runtimeAccount=null)
            }
        }
    }
    fun reloadRemote(){
        val gateway=remote?:return;val uid=verifiedUid?:return
        if(mutable.value.busy)return
        mutable.value=mutable.value.copy(saving=true,serverError=false)
        viewModelScope.launch{
            try{load(uid,gateway)}
            catch(e:CancellationException){throw e}
            catch(_:Exception){revision=null;mutable.value=mutable.value.copy(saving=false,serverError=true,runtimeHome=false,runtimeAccount=null)}
        }
    }
    fun recordAccess():RuntimeRecordAccess? {
        val uid=verifiedUid?:return null
        if(!auth.production||!mutable.value.runtimeHome||auth.currentUid()!=uid)return null
        return RuntimeRecordAccess(uid,
            currentUid={auth.currentUid()?.takeIf{it==verifiedUid&&mutable.value.runtimeHome&&mutable.value.runtimeAccount?.registered==true&&!mutable.value.busy}},
            healthAllowed={mutable.value.runtimeHome&&mutable.value.draft.consent.adultConfirmed&&mutable.value.draft.consent.healthDataAccepted&&!mutable.value.busy})
    }
    fun editProfile(){
        if(!mutable.value.runtimeHome||mutable.value.busy||remote==null)return
        coordinator.editServerProfile();publish()
    }
    fun refreshAccount(){
        if(!mutable.value.runtimeHome||mutable.value.busy||remote==null)return
        reloadRemote()
    }
    suspend fun demoCommunityToken():String? {
        val before=mutable.value
        if(auth.production||!before.reviewed||before.stage!=OnboardingStage.REVIEW||!before.draft.consent.adultConfirmed||!before.draft.consent.termsAccepted)return null
        val token=auth.demoIdentityToken()
        return if(mutable.value===before)token else null
    }
    fun signOut() {
        if (mutable.value.busy) return
        verifiedUid=null;revision=null
        auth.signOut()
        coordinator.signOut()
        publish()
    }
    override fun onCleared() { verifiedUid=null;revision=null;auth.signOut();coordinator.signOut();super.onCleared() }
}
