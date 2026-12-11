package com.haebi.fitpartner.records

import com.haebi.fitpartner.runtime.RuntimeRoute
import com.haebi.fitpartner.runtime.RuntimeTransport
import org.json.JSONObject

/** Explicit foreground sync only, no background uploads, AI or billing authority. */
class RuntimeRecordSyncClient(private val transport:RuntimeTransport){
    private val fields=setOf("consent","accountRevision","revision","epoch","exists","count")
    private fun JSONObject.long(k:String):Long=when(val n=get(k)){is Int->n.toLong();is Long->n;else->error("Invalid sync number")}
    private fun JSONObject.bool(k:String)=get(k) as? Boolean?:error("Invalid sync flag")
    private fun parse(j:JSONObject,withEntries:Boolean=false):SyncMetadata{
        require(j.keys().asSequence().toSet()==if(withEntries)fields+"entries" else fields)
        val count=j.long("count");require(count in 0..MAX_SYNC_ENTRIES.toLong())
        return SyncMetadata(j.bool("consent"),j.long("accountRevision"),j.long("revision"),j.long("epoch"),j.bool("exists"),count.toInt())
    }
    internal suspend fun status(uid:String)=parse(transport.call(uid,RuntimeRoute.RECORDS_STATUS,JSONObject()))
    internal suspend fun consent(uid:String,meta:SyncMetadata,accepted:Boolean):SyncMetadata{
        val result=parse(transport.call(uid,RuntimeRoute.RECORDS_CONSENT,JSONObject().put("version","v1")
            .put("accepted",accepted).put("expectedRevision",meta.accountRevision)))
        require(result.accountRevision==meta.accountRevision+1&&result.consent==accepted)
        return result
    }
    internal suspend fun read(uid:String):RemoteSyncSnapshot{
        val j=transport.call(uid,RuntimeRoute.RECORDS_READ,JSONObject())
        return RemoteSyncSnapshot(parse(j,true),SyncBundle.decode(j.getJSONArray("entries")))
    }
    internal suspend fun write(uid:String,meta:SyncMetadata,bundle:SyncBundle):SyncMetadata{
        require(meta.consent)
        val result=parse(transport.call(uid,RuntimeRoute.RECORDS_WRITE,JSONObject()
            .put("expectedAccountRevision",meta.accountRevision).put("expectedRevision",meta.revision)
            .put("expectedEpoch",meta.epoch).put("entries",bundle.json())))
        require(result.consent&&result.accountRevision==meta.accountRevision&&result.epoch==meta.epoch&&
            result.revision==meta.revision+1&&result.exists&&result.count==bundle.entries.size)
        return result
    }
    internal suspend fun erase(uid:String,meta:SyncMetadata):SyncMetadata{
        val result=parse(transport.call(uid,RuntimeRoute.RECORDS_ERASE,JSONObject().put("expectedRevision",meta.revision).put("expectedEpoch",meta.epoch)))
        require(!result.exists&&result.count==0&&result.revision==meta.revision+(if(meta.exists)1L else 0L)&&
            result.epoch==meta.epoch+(if(meta.exists)1L else 0L))
        return result
    }
}
