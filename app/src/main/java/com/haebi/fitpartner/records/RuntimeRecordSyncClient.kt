package com.haebi.fitpartner.records

import com.haebi.fitpartner.runtime.RuntimeRoute
import com.haebi.fitpartner.runtime.RuntimeTransport
import org.json.JSONObject
import org.json.JSONArray
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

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
        require(meta.consent&&legacySyncFits(bundle))
        val result=parse(transport.call(uid,RuntimeRoute.RECORDS_WRITE,JSONObject()
            .put("expectedAccountRevision",meta.accountRevision).put("expectedRevision",meta.revision)
            .put("expectedEpoch",meta.epoch).put("entries",bundle.json())))
        require(result.consent&&result.accountRevision==meta.accountRevision&&result.epoch==meta.epoch&&
            result.revision==meta.revision+1&&result.exists&&result.count==bundle.entries.size)
        return result
    }
    private fun expected(meta:SyncMetadata)=JSONObject().put("expectedAccountRevision",meta.accountRevision)
        .put("expectedRevision",meta.revision).put("expectedEpoch",meta.epoch)
    private fun metaOnly(j:JSONObject):SyncMetadata{
        val value=JSONObject()
        fields.forEach{k->value.put(k,j.get(k))}
        return parse(value)
    }
    private fun keys(j:JSONObject,expected:Set<String>)=require(j.keys().asSequence().toSet()==expected)
    /** Every page is bound to the same server account revision, backup revision and deletion epoch. */
    internal suspend fun readBulk(uid:String,authorized:()->Boolean,progress:(Int,Int)->Unit={_,_->}):RemoteSyncSnapshot{
        check(authorized())
        val manifest=transport.call(uid,RuntimeRoute.RECORDS_V2_MANIFEST,JSONObject())
        keys(manifest,fields+"pages")
        val meta=metaOnly(manifest);require(meta.consent)
        val pages=manifest.long("pages").also{require(it in 0..SYNC_MAX_PARTS.toLong())}.toInt()
        require(if(meta.exists)pages>0 else pages==0&&meta.count==0)
        val all=mutableListOf<SyncEntry>()
        progress(0,pages)
        for(index in 0 until pages){
            check(authorized())
            val j=transport.call(uid,RuntimeRoute.RECORDS_V2_PAGE,expected(meta).put("index",index))
            keys(j,fields+setOf("index","pages","entries"))
            require(metaOnly(j)==meta&&j.long("index")==index.toLong()&&j.long("pages")==pages.toLong())
            val part=j.getJSONArray("entries")
            require(part.length()<=SYNC_PAGE_ENTRIES&&part.toString().toByteArray(Charsets.UTF_8).size<=SYNC_PAGE_BYTES)
            val bundle=withContext(Dispatchers.Default){SyncBundle.decode(part)}
            all+=bundle.entries;require(all.size<=meta.count)
            check(authorized());progress(index+1,pages)
        }
        check(authorized());check(status(uid)==meta);check(authorized())
        return RemoteSyncSnapshot(meta,withContext(Dispatchers.Default){SyncBundle(all)})
    }
    /** Send only changed entries, including explicit tombstones. Stage all parts before one CAS commit. */
    internal suspend fun writeBulk(uid:String,remote:RemoteSyncSnapshot,desired:SyncBundle,authorized:()->Boolean,
        progress:(Int,Int)->Unit={_,_->}):SyncMetadata{
        check(authorized()&&remote.meta.consent)
        val delta=withContext(Dispatchers.Default){changedSyncEntries(remote.bundle,desired)}
        require(delta.isNotEmpty())
        val pages=withContext(Dispatchers.Default){syncPages(delta)}
        val key=UUID.randomUUID().toString()
        val meta=remote.meta
        fun checkDraft(j:JSONObject,next:Int){
            keys(j,setOf("draftId","next","parts"))
            require(j.get("draftId")==key&&j.long("next")==next.toLong()&&j.long("parts")==pages.size.toLong())
        }
        var committed=false
        var attemptedCommit=false
        try{
            val draft=transport.call(uid,RuntimeRoute.RECORDS_V2_BEGIN,expected(meta)
                .put("requestKey",key).put("parts",pages.size).put("patchCount",delta.size).put("targetCount",desired.entries.size))
            checkDraft(draft,0);progress(0,pages.size)
            for((index,entries) in pages.withIndex()){
                check(authorized())
                val body=JSONArray().apply{entries.forEach{put(it.json())}}
                val reply=transport.call(uid,RuntimeRoute.RECORDS_V2_STAGE,JSONObject()
                    .put("draftId",key).put("index",index).put("entries",body))
                checkDraft(reply,index+1);check(authorized());progress(index+1,pages.size)
            }
            check(authorized());attemptedCommit=true
            val result=parse(transport.call(uid,RuntimeRoute.RECORDS_V2_COMMIT,JSONObject().put("draftId",key)))
            require(result.consent&&result.accountRevision==meta.accountRevision&&result.epoch==meta.epoch&&
                result.revision==meta.revision+1&&result.exists&&result.count==desired.entries.size)
            committed=true
            check(authorized());return result
        }catch(e:CancellationException){throw e}
        catch(e:Exception){
            // Do not retry/erase committed data after an unknown commit outcome.
            // Only the draft with this exact ID can be discarded before commit was attempted.
            if(!attemptedCommit&&!committed&&authorized()){
                try{
                    val reply=transport.call(uid,RuntimeRoute.RECORDS_V2_DISCARD,JSONObject().put("draftId",key))
                    keys(reply,setOf("discarded"));reply.bool("discarded")
                }catch(c:CancellationException){throw c}catch(_:Exception){}
            }
            throw e
        }
    }
    internal suspend fun erase(uid:String,meta:SyncMetadata):SyncMetadata{
        val result=parse(transport.call(uid,RuntimeRoute.RECORDS_ERASE,JSONObject().put("expectedRevision",meta.revision).put("expectedEpoch",meta.epoch)))
        require(!result.exists&&result.count==0&&result.revision==meta.revision+(if(meta.exists)1L else 0L)&&
            result.epoch==meta.epoch+(if(meta.exists)1L else 0L))
        return result
    }
}
