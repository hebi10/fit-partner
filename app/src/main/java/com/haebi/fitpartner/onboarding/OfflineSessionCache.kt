package com.haebi.fitpartner.onboarding

import android.content.Context
import android.os.SystemClock
import android.provider.Settings
import android.util.AtomicFile
import com.haebi.fitpartner.records.PrivateRecordRow
import com.haebi.fitpartner.records.RecordCipher
import com.haebi.fitpartner.records.accountHash
import com.haebi.fitpartner.runtime.RuntimeAccountStatus
import com.haebi.fitpartner.runtime.RuntimeProfileCodec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File

data class OfflineClockReading(val bootCount:Int,val elapsedMs:Long)
private const val MAX_OFFLINE_MS=24*60*60*1000L

/** An offline identity is a short, device-local continuation of a server-verified account,
 * never an AI, purchase or remote authorization. Reboot or unknown clock requires online verification.
 */
class OfflineSessionSnapshot(val draft:OnboardingDraft,val accountRevision:Long,val profileRevision:Long,
    val serverNow:Long,val clock:OfflineClockReading){
    init{
        require(OnboardingValidation.all(draft).isEmpty()&&draft.consent.adultConfirmed&&draft.consent.healthDataAccepted)
        require(accountRevision in 1..1_000_000_000_000L&&profileRevision in 1..accountRevision&&serverNow>=0)
        require(clock.bootCount>=0&&clock.elapsedMs in 0..Long.MAX_VALUE-MAX_OFFLINE_MS)
    }
    fun remaining(now:OfflineClockReading):Long{
        if(now.bootCount!=clock.bootCount||now.elapsedMs<clock.elapsedMs)return 0
        return (MAX_OFFLINE_MS-(now.elapsedMs-clock.elapsedMs)).coerceAtLeast(0)
    }
    fun localAccount()=RuntimeAccountStatus(true,accountRevision,false,false,false,"verification_required",
        null,serverNow,emptySet(),profileRevision)
    override fun toString()="OfflineSessionSnapshot(redacted)"
    internal fun encode()=JSONObject().put("schema",1).put("profile",RuntimeProfileCodec.encode(draft))
        .put("accountRevision",accountRevision).put("profileRevision",profileRevision).put("serverNow",serverNow)
        .put("bootCount",clock.bootCount).put("elapsedMs",clock.elapsedMs).toString()
    companion object{
        internal fun decode(raw:String):OfflineSessionSnapshot{
            val j=JSONObject(raw)
            require(j.keys().asSequence().toSet()==setOf("schema","profile","accountRevision","profileRevision","serverNow","bootCount","elapsedMs")&&j.getInt("schema")==1)
            return OfflineSessionSnapshot(RuntimeProfileCodec.decode(j.getJSONObject("profile")),j.getLong("accountRevision"),
                j.getLong("profileRevision"),j.getLong("serverNow"),OfflineClockReading(j.getInt("bootCount"),j.getLong("elapsedMs")))
        }
    }
}
interface OfflineSessionCache{
    fun now():OfflineClockReading
    suspend fun read(uid:String):OfflineSessionSnapshot?
    suspend fun save(uid:String,value:OfflineSessionSnapshot)
    suspend fun clear(uid:String)
}

/** Separate owner-bound key and no-backup atomic file. No token/password, plaintext cache or server role. */
internal class EncryptedOfflineSessionCache(context:Context,private val currentUid:()->String?,
    private val clock:()->OfflineClockReading={OfflineClockReading(
        Settings.Global.getInt(context.applicationContext.contentResolver,Settings.Global.BOOT_COUNT,-1),SystemClock.elapsedRealtime())}
):OfflineSessionCache{
    private val ctx=context.applicationContext
    override fun now()=clock()
    private fun owner(uid:String)=accountHash("offline-profile:"+accountHash(uid))
    private fun file(uid:String)=AtomicFile(File(File(ctx.noBackupFilesDir,"fp-offline-session-v1"),owner(uid)+".bin"))
    private fun verify(uid:String){check(uid.isNotBlank()&&currentUid()==uid){"Account changed"}}
    override suspend fun read(uid:String):OfflineSessionSnapshot?=withContext(Dispatchers.IO){
        synchronized(lock){
            verify(uid)
            val f=file(uid)
            val raw=try{f.openRead().use{input->
                val buffer=ByteArray(16_414);var n=0
                while(n<buffer.size){
                    val read=input.read(buffer,n,buffer.size-n)
                    if(read<0)break
                    check(read>0);n+=read
                }
                require(n in 30..16_413)
                buffer.copyOf(n)
            }}catch(_:java.io.FileNotFoundException){return@synchronized null}
            val v=OfflineSessionSnapshot.decode(RecordCipher(owner(uid)).decrypt(PrivateRecordRow(owner(uid),SLOT,1,raw)))
            verify(uid)
            v.takeIf{it.remaining(now())>0}
        }
    }
    override suspend fun save(uid:String,value:OfflineSessionSnapshot)=withContext(Dispatchers.IO){
        synchronized(lock){
            verify(uid);check(value.remaining(now())>0)
            val f=file(uid);val folder=requireNotNull(f.baseFile.parentFile);check(folder.isDirectory||folder.mkdirs())
            val data=RecordCipher(owner(uid)).encrypt(SLOT,1,value.encode(),!f.baseFile.exists())
            val out=f.startWrite()
            try{out.write(data);verify(uid);f.finishWrite(out)}catch(e:Exception){f.failWrite(out);throw e}
            verify(uid)
        }
    }
    override suspend fun clear(uid:String)=withContext(Dispatchers.IO){
        synchronized(lock){
            verify(uid)
            RecordCipher(owner(uid)).destroyKey()
            val f=file(uid);f.delete();check(!f.baseFile.exists())
        }
    }
    private companion object{
        val lock=Any()
        const val SLOT="00000000-0000-0000-0000-000000000001"
    }
}
