package com.haebi.fitpartner.onboarding

import java.security.MessageDigest
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.haebi.fitpartner.runtime.RuntimeAccountStatus
import com.haebi.fitpartner.runtime.RuntimeProfileGateway
import com.haebi.fitpartner.records.RuntimeRecordAccess
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import com.haebi.fitpartner.runtime.RuntimeNetworkUnavailable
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
    val runtimeAccount:RuntimeAccountStatus?=null,
    val offline:Boolean=false
){
    val busy get()=authenticating||saving
}

class OnboardingViewModel(private val auth: AuthGateway,private val remote:RuntimeProfileGateway?=null,
    private val offlineCache:OfflineSessionCache?=null) : ViewModel() {
    private val coordinator = OnboardingCoordinator()
    @Volatile private var verifiedUid:String?=null
    private var revision:Long?=null
    private val mutable = MutableStateFlow(OnboardingUiState())
    val state = mutable.asStateFlow()
    val authAvailable get() = auth.available && (!auth.production||remote!=null)
    val productionMode get()=auth.production
    val termsUrl get()=auth.termsUrl
    val privacyUrl get()=auth.privacyUrl
    @Volatile private var offlineSnapshot:OfflineSessionSnapshot?=null
    private var offlineExpiry:Job?=null
    init{restorePreviousSession()}

    private fun publish(issues: Set<ValidationIssue> = emptySet(), reviewed: Boolean = false, account:RuntimeAccountStatus?=null,offline:Boolean=false) {
        val consent=coordinator.draft.consent
        val owner=verifiedUid?.takeIf{!auth.production&&reviewed&&coordinator.stage==OnboardingStage.REVIEW&&consent.adultConfirmed&&consent.healthDataAccepted}?.let{uid->
            "fixture-photo-"+MessageDigest.getInstance("SHA-256").digest(uid.toByteArray(Charsets.UTF_8)).joinToString(""){"%02x".format(it.toInt() and 255)}
        }
        mutable.value = OnboardingUiState(coordinator.stage, coordinator.draft, issues, reviewed = reviewed, fixturePhotoOwner=owner,
            runtimeHome=account?.registered==true,runtimeAccount=account,offline=offline)
    }
    private fun checkSession(uid:String){check(verifiedUid==uid && (!auth.production||auth.currentUid()==uid))}
    private suspend fun load(uid:String,gateway:RuntimeProfileGateway){
        val profile=gateway.get(uid);checkSession(uid)
        // A successful server profile read supersedes the old offline identity.
        // If the subsequent account read fails, never revive the earlier snapshot.
        offlineCache?.clear(uid)
        val account=gateway.status(uid);checkSession(uid)
        check(account.registered==(profile.draft!=null)&&account.profileRevision==profile.revision)
        check(account.aiConsent==(profile.draft?.consent?.accessMode()==AccessMode.AI_ELIGIBLE))
        stopOffline()
        revision=profile.revision
        if(profile.draft!=null){
            if(offlineCache!=null&&profile.draft.consent.healthDataAccepted){
                try{
                    val value=OfflineSessionSnapshot(profile.draft,account.accountRevision,account.profileRevision,account.serverNow,offlineCache.now())
                    offlineCache.save(uid,value)
                }catch(e:CancellationException){throw e}
                catch(_:Exception){/* Online use remains available; cold offline restore will fail closed. */}
            }
            checkSession(uid)
            coordinator.restoreServerProfile(profile.draft)
            publish(reviewed=true,account=account)
        }else{
            coordinator.editServerProfile()
            publish()
        }
    }
    private fun stopOffline(){offlineExpiry?.cancel();offlineExpiry=null;offlineSnapshot=null}
    private fun offlineValid():Boolean{
        val value=offlineSnapshot?:return false
        val cache=offlineCache?:return false
        return runCatching{value.remaining(cache.now())>0}.getOrDefault(false)
    }
    private suspend fun activateOffline(uid:String):Boolean{
        val cache=offlineCache?:return false
        if(!auth.production||auth.currentUid()!=uid||verifiedUid!=uid)return false
        val saved=try{cache.read(uid)}catch(e:CancellationException){throw e}catch(_:Exception){null}?:return false
        val duration=runCatching{saved.remaining(cache.now())}.getOrDefault(0L)
        if(duration<=0||auth.currentUid()!=uid||verifiedUid!=uid)return false
        stopOffline();offlineSnapshot=saved;revision=null
        coordinator.restoreServerProfile(saved.draft)
        publish(reviewed=true,account=saved.localAccount(),offline=true)
        offlineExpiry=viewModelScope.launch{
            // Check the same UID and monotonic deadline, including after device sleep.
            while(mutable.value.offline&&verifiedUid==uid){
                val remaining=runCatching{saved.remaining(cache.now())}.getOrDefault(0L)
                if(remaining<=0||auth.currentUid()!=uid){
                    if(auth.currentUid()==uid)invalidateAndSignOut(uid)
                    else{stopOffline();verifiedUid=null;revision=null;coordinator.signOut();publish()}
                    break
                }
                delay(minOf(remaining,30_000L))
            }
        }
        return true
    }
    private fun restorePreviousSession(){
        val gateway=remote?:return
        if(offlineCache==null||!auth.production||!auth.available)return
        val uid=runCatching{auth.currentUid()}.getOrNull()?.takeIf{it.isNotBlank()}?:return
        coordinator.onVerifiedSession(uid);verifiedUid=uid
        mutable.value=mutable.value.copy(authenticating=true)
        viewModelScope.launch{
            try{load(uid,gateway)}
            catch(e:CancellationException){throw e}
            catch(e:Exception){
                if(e is RuntimeNetworkUnavailable&&activateOffline(uid))return@launch
                invalidateAndSignOut(uid)
            }
        }
    }
    private suspend fun invalidateAndSignOut(uid:String){
        try{offlineCache?.clear(uid)}catch(e:CancellationException){throw e}catch(_:Exception){}
        stopOffline();verifiedUid=null;revision=null;auth.signOut();coordinator.signOut();publish()
        mutable.value=mutable.value.copy(authError=true)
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
                val uid=verifiedUid
                if(uid!=null)invalidateAndSignOut(uid)
                else{stopOffline();revision=null;auth.signOut();coordinator.signOut();publish()
                    mutable.value=mutable.value.copy(authError=true)}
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
        offlineExpiry?.cancel();offlineExpiry=null
        mutable.value=mutable.value.copy(saving=true,serverError=false)
        viewModelScope.launch{
            try{load(uid,gateway)}
            catch(e:CancellationException){throw e}
            catch(e:Exception){
                if(e is RuntimeNetworkUnavailable&&activateOffline(uid))return@launch
                stopOffline();revision=null
                try{offlineCache?.clear(uid)}catch(c:CancellationException){throw c}catch(_:Exception){}
                mutable.value=mutable.value.copy(saving=false,serverError=true,runtimeHome=false,runtimeAccount=null,offline=false)
            }
        }
    }
    fun recordAccess():RuntimeRecordAccess? {
        val uid=verifiedUid?:return null
        if(!auth.production||!mutable.value.runtimeHome||auth.currentUid()!=uid)return null
        return RuntimeRecordAccess(uid,
            currentUid={auth.currentUid()?.takeIf{it==verifiedUid&&mutable.value.runtimeHome&&mutable.value.runtimeAccount?.registered==true&&!mutable.value.busy&&(!mutable.value.offline||offlineValid())}},
            healthAllowed={mutable.value.runtimeHome&&mutable.value.draft.consent.adultConfirmed&&mutable.value.draft.consent.healthDataAccepted&&!mutable.value.busy&&(!mutable.value.offline||offlineValid())})
    }
    fun editProfile(){
        if(!mutable.value.runtimeHome||mutable.value.busy||remote==null||mutable.value.offline)return
        val uid=verifiedUid?:return
        if(offlineCache==null){coordinator.editServerProfile();publish();return}
        mutable.value=mutable.value.copy(saving=true,serverError=false)
        viewModelScope.launch{
            try{offlineCache.clear(uid);checkSession(uid);coordinator.editServerProfile();publish()}
            catch(e:CancellationException){throw e}
            catch(_:Exception){mutable.value=mutable.value.copy(saving=false,serverError=true)}
        }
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
        val uid=verifiedUid
        if(offlineCache==null||uid==null){finishSignOut();return}
        mutable.value=mutable.value.copy(saving=true)
        viewModelScope.launch{
            try{offlineCache.clear(uid)}catch(e:CancellationException){throw e}catch(_:Exception){}
            finally{finishSignOut()}
        }
    }
    private fun finishSignOut(){
        stopOffline();verifiedUid=null;revision=null;auth.signOut();coordinator.signOut();publish()
    }
    override fun onCleared(){
        stopOffline();verifiedUid=null;revision=null
        // The production SDK retains its device session for a later authenticated restore.
        // Explicit sign-out still clears both session and offline cache.
        if(offlineCache==null)auth.signOut()
        coordinator.signOut();super.onCleared()
    }
}
