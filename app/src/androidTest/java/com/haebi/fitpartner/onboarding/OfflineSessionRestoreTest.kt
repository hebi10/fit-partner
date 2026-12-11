package com.haebi.fitpartner.onboarding

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.haebi.fitpartner.records.accountHash
import com.haebi.fitpartner.runtime.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class OfflineSessionRestoreTest{
    private val profile=OnboardingDraft(ConsentDraft(true,true,true,true,true),BasicProfileDraft(goal=Goal.FITNESS),
        TrainingProfileDraft(Experience.BEGINNER,3,emptySet(),true,emptySet(),true),"Asia/Seoul")
    private class FixtureAuth(@Volatile var uid:String?):AuthGateway{
        override val available=true
        override val production=true
        override fun currentUid()=uid
        override suspend fun authenticate(email:String,password:String,register:Boolean):String=error("No sign-in request in restore")
        override fun signOut(){uid=null}
    }
    private class Gateway(private val profile:OnboardingDraft):RuntimeProfileGateway{
        @Volatile var mode="offline"
        override suspend fun get(uid:String):RemoteProfile=when(mode){
            "offline"->throw RuntimeNetworkUnavailable()
            "denied"->throw RuntimeRequestException(403)
            else->RemoteProfile(2,profile)
        }
        override suspend fun save(uid:String,revision:Long,draft:OnboardingDraft):Long=error("No writes in restore")
        override suspend fun status(uid:String):RuntimeAccountStatus{
            check(mode=="online")
            return RuntimeAccountStatus(true,3,true,true,true,"paid_active",100000,10000,
                setOf("profile","planGeneration","billingRefresh","privateMedia","mediaPublication"),2)
        }
    }
    @Test fun encryptedSnapshotRestoresOnlyLocalModeThenRechecksOnlineAndClearsOnSignout()=runBlocking{
        val ctx=InstrumentationRegistry.getInstrumentation().targetContext
        val uid="fixture-offline-"+UUID.randomUUID()
        val other="fixture-offline-"+UUID.randomUUID()
        val auth=FixtureAuth(uid);val remote=Gateway(profile)
        var clock=OfflineClockReading(5,1000)
        val store=EncryptedOfflineSessionCache(ctx,auth::currentUid){clock}
        val snapshot=OfflineSessionSnapshot(profile,3,2,10000,clock)
        try{
            store.save(uid,snapshot)
            val file=File(File(ctx.noBackupFilesDir,"fp-offline-session-v1"),accountHash("offline-profile:"+accountHash(uid))+".bin")
            assertTrue(file.isFile)
            assertFalse(file.readBytes().toString(Charsets.UTF_8).contains("Asia/Seoul"))
            assertEquals(profile,requireNotNull(store.read(uid)).draft)
            assertFalse(runCatching{store.read(other)}.isSuccess)
            auth.uid=other;assertNull(store.read(other));auth.uid=uid
            clock=OfflineClockReading(6,1000);assertNull(store.read(uid))
            clock=OfflineClockReading(5,86401000);assertNull(store.read(uid))
            clock=OfflineClockReading(5,2000)
            val model=withContext(Dispatchers.Main){OnboardingViewModel(auth,remote,store)}
            val offline=withTimeout(15000){model.state.first{it.runtimeHome&&!it.busy}}
            assertTrue(offline.offline);assertTrue(requireNotNull(offline.runtimeAccount).features.isEmpty())
            val access=requireNotNull(model.recordAccess());assertTrue(access.healthAllowed());assertEquals(uid,access.currentUid())
            remote.mode="online"
            withContext(Dispatchers.Main){model.refreshAccount()}
            val online=withTimeout(15000){model.state.first{it.runtimeHome&&!it.offline&&!it.busy}}
            assertTrue(requireNotNull(online.runtimeAccount).aiConsent)
            assertNotNull(store.read(uid))
            withContext(Dispatchers.Main){model.signOut()}
            withTimeout(15000){model.state.first{!it.runtimeHome&&!it.busy&&it.stage==OnboardingStage.AUTH_REQUIRED}}
            assertNull(auth.currentUid());assertFalse(file.exists())
        }finally{auth.uid=uid;store.clear(uid);auth.signOut()}
        Unit
    }
    @Test fun explicitServerDenialNeverRestoresOfflineIdentity()=runBlocking{
        val ctx=InstrumentationRegistry.getInstrumentation().targetContext
        val uid="fixture-denied-"+UUID.randomUUID()
        val auth=FixtureAuth(uid);val remote=Gateway(profile).apply{mode="denied"}
        val store=EncryptedOfflineSessionCache(ctx,auth::currentUid){OfflineClockReading(4,1000)}
        try{
            store.save(uid,OfflineSessionSnapshot(profile,3,2,10000,OfflineClockReading(4,500)))
            val model=withContext(Dispatchers.Main){OnboardingViewModel(auth,remote,store)}
            val denied=withTimeout(15000){model.state.first{it.authError&&!it.busy}}
            assertFalse(denied.runtimeHome);assertFalse(denied.offline);assertNull(auth.currentUid());assertNull(model.recordAccess())
        }finally{auth.uid=uid;store.clear(uid);auth.signOut()}
        Unit
    }
}
