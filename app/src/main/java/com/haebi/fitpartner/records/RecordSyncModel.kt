package com.haebi.fitpartner.records

import com.haebi.fitpartner.health.HealthSnapshot
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate

internal const val SYNC_PAGE_ENTRIES=256
internal const val SYNC_PAGE_BYTES=384*1024
internal const val SYNC_MAX_PARTS=32
internal const val MAX_SYNC_ENTRIES=4000
internal const val MAX_SYNC_BYTES=2*1024*1024
internal const val SYNC_HTTP_LIMIT=SYNC_PAGE_BYTES+8192
internal val syncKinds=setOf("checkin","meal","workout","session","report-selection","report-archive")
private const val DELETED="deleted"

internal data class SyncKey(val kind:String,val id:String):Comparable<SyncKey>{
    init{
        require(kind in syncKinds)
        require(when(kind){
            "checkin"->runCatching{LocalDate.parse(id).toString()==id&&id.matches(Regex("[0-9]{4}-[0-9]{2}-[0-9]{2}"))}.getOrDefault(false)
            "report-selection"->id.matches(Regex("(day:[0-9]{4}-[0-9]{2}-[0-9]{2}|week:[0-9]{4}-W[0-9]{2}|month:[0-9]{4}-[0-9]{2})"))
            "report-archive"->id.matches(Regex("[a-f0-9]{64}"))
            "session"->id.matches(Regex("[A-Za-z0-9_-]{8,80}-[0-9]{4}-[0-9]{2}-[0-9]{2}"))
            else->id.matches(Regex("[A-Za-z0-9_-]{8,80}"))
        })
    }
    override fun compareTo(other:SyncKey)=(kind+"|"+id).compareTo(other.kind+"|"+other.id)
    override fun toString()="SyncKey(redacted)"
}
internal data class SyncEntry(val key:SyncKey,val value:String?){
    val marker get()=value?.let(::recordDigest)?:DELETED
    fun json()=JSONObject().put("kind",key.kind).put("id",key.id).put("value",value?:JSONObject.NULL)
    override fun toString()="SyncEntry(redacted)"
    companion object{
        /** Parse into existing domain models and re-encode canonical JSON before any local write. */
        fun checked(key:SyncKey,raw:String?):SyncEntry{
            if(raw==null)return SyncEntry(key,null)
            require(raw.toByteArray(Charsets.UTF_8).size in 1..12000)
            val canonical=when(key.kind){
                "checkin"->HealthSnapshot.encode(HealthSnapshot.checkIn(raw).also{require(it.date.toString()==key.id)})
                "meal"->HealthSnapshot.encode(HealthSnapshot.meal(raw).also{require(it.id==key.id&&it.foodName.none(Char::isISOControl))})
                "workout"->ManualWorkoutCodec.encode(ManualWorkoutCodec.decode(raw).also{require(it.id==key.id)})
                "session"->GuidedSessionCodec.encode(GuidedSessionCodec.decode(raw).also{require(it.state.terminal&&it.state.plan.id==key.id)})
                "report-selection"->SavedReportSelection.decode(raw).also{require(it.periodKey==key.id)}.encode()
                "report-archive"->ArchivedRuntimeReport.decode(raw).also{require(it.id==key.id)}.encode()
                else->error("Unsupported record")
            }
            require(JSONObject().put("schema",1).put("kind",key.kind).put("id",key.id).put("value",canonical).toString()
                .toByteArray(Charsets.UTF_8).size<=16_384){"Record capacity reached"}
            return SyncEntry(key,canonical)
        }
        fun decode(j:JSONObject):SyncEntry{
            require(j.keys().asSequence().toSet()==setOf("kind","id","value"))
            val k=SyncKey(j.get("kind") as? String?:error("Invalid kind"),j.get("id") as? String?:error("Invalid ID"))
            return checked(k,if(j.isNull("value"))null else j.get("value") as? String?:error("Invalid value"))
        }
    }
}
internal class SyncBundle(input:List<SyncEntry>){
    val entries=input.sortedBy{it.key}
    init{
        require(entries.size<=MAX_SYNC_ENTRIES&&entries.map{it.key}.distinct().size==entries.size)
        require(json().toString().toByteArray(Charsets.UTF_8).size<=MAX_SYNC_BYTES){"Backup capacity reached"}
        val workoutIds=entries.mapNotNull{e->
            val raw=e.value?:return@mapNotNull null
            when(e.key.kind){"session"->GuidedSessionCodec.decode(raw).state.sessionId;"workout"->e.key.id;else->null}
        }
        require(workoutIds.distinct().size==workoutIds.size){"Duplicate workout identity"}
    }
    fun json()=JSONArray().apply{entries.forEach{put(it.json())}}
    val live get()=entries.filter{it.value!=null}
    val markers get()=entries.associate{it.key to it.marker}
    override fun equals(other:Any?)=other is SyncBundle&&entries==other.entries
    override fun hashCode()=entries.hashCode()
    override fun toString()="SyncBundle(redacted)"
    companion object{
        fun decode(a:JSONArray):SyncBundle{
            require(a.length()<=MAX_SYNC_ENTRIES)
            return SyncBundle((0 until a.length()).map{SyncEntry.decode(a.getJSONObject(it))})
        }
    }
}
/** Keep the old transport limits per page, regardless of the total backup size. */
internal fun syncPages(entries:List<SyncEntry>):List<List<SyncEntry>>{
    val pages=mutableListOf<List<SyncEntry>>()
    var batch=mutableListOf<SyncEntry>()
    var bytes=2
    for(e in entries.sortedBy{it.key}){
        val size=e.json().toString().toByteArray(Charsets.UTF_8).size
        require(size+2<=SYNC_PAGE_BYTES)
        if(batch.isNotEmpty()&&(batch.size==SYNC_PAGE_ENTRIES||bytes+size+1>SYNC_PAGE_BYTES)){
            pages+=batch;batch=mutableListOf();bytes=2
        }
        bytes+=size+(if(batch.isEmpty())0 else 1);batch+=e
    }
    if(batch.isNotEmpty())pages+=batch
    require(pages.size<=SYNC_MAX_PARTS)
    return pages
}
internal fun changedSyncEntries(remote:SyncBundle,desired:SyncBundle):List<SyncEntry>{
    val old=remote.entries.associateBy{it.key}
    val next=desired.entries.associateBy{it.key}
    require(next.keys.containsAll(old.keys)){"Deletion must use a tombstone"}
    return desired.entries.filter{old[it.key]!=it}
}
internal fun legacySyncFits(bundle:SyncBundle)=bundle.entries.size<=SYNC_PAGE_ENTRIES&&
    bundle.json().toString().toByteArray(Charsets.UTF_8).size<=SYNC_PAGE_BYTES

internal data class SyncBaseline(val revision:Long,val epoch:Long,val markers:Map<SyncKey,String>){
    init{
        require(revision in 0..1_000_000_000_000L&&epoch in 0..revision&&markers.size<=MAX_SYNC_ENTRIES)
        require(markers.values.all{it==DELETED||it.matches(Regex("[a-f0-9]{64}"))})
    }
    override fun toString()="SyncBaseline(redacted)"
}
internal data class SyncMetadata(val consent:Boolean,val accountRevision:Long,val revision:Long,val epoch:Long,val exists:Boolean,val count:Int){
    init{require(accountRevision in 1..1_000_000_000_000L&&revision in 0..1_000_000_000_000L&&epoch in 0..revision&&count in 0..MAX_SYNC_ENTRIES)
        require(if(exists)revision>0 else count==0)}
}
internal data class RemoteSyncSnapshot(val meta:SyncMetadata,val bundle:SyncBundle){
    init{require(meta.consent&&meta.count==bundle.entries.size&&(!meta.exists||meta.revision>0))}
}
internal data class LocalSyncSnapshot(val bundle:SyncBundle,val baseline:SyncBaseline?)
internal data class SyncConflict(val key:SyncKey,val local:SyncEntry,val remote:SyncEntry){
    override fun toString()="SyncConflict(redacted)"
}
internal enum class SyncChoice{DEVICE,SERVER}
internal class SyncPreview(val local:LocalSyncSnapshot,val remote:RemoteSyncSnapshot,val merged:List<SyncEntry>,
    val conflicts:List<SyncConflict>){
    fun resolve(choices:Map<SyncKey,SyncChoice>):SyncBundle{
        require(choices.keys==conflicts.map{it.key}.toSet())
        return SyncBundle(merged+conflicts.map{if(choices[it.key]==SyncChoice.DEVICE)it.local else it.remote})
    }
    override fun toString()="SyncPreview(redacted)"
}
/** Three-way merge. Absence after a known baseline is a deletion; unknown absence is not.
 * Server tombstones and erased epochs never silently resurrect an old device's record.
 */
internal fun previewSync(local:LocalSyncSnapshot,remote:RemoteSyncSnapshot):SyncPreview{
    val l=local.bundle.entries.associateBy{it.key};val r=remote.bundle.entries.associateBy{it.key}
    val base=local.baseline?.takeIf{it.epoch==remote.meta.epoch&&it.revision<=remote.meta.revision}
    val reset=local.baseline?.let{it.epoch!=remote.meta.epoch||it.revision>remote.meta.revision}==true||
        (local.baseline==null&&remote.meta.epoch>0)
    val keys=(l.keys+r.keys+base?.markers.orEmpty().keys).sorted()
    require(keys.size<=MAX_SYNC_ENTRIES){"Backup capacity reached"}
    val result=mutableListOf<SyncEntry>();val conflicts=mutableListOf<SyncConflict>()
    for(key in keys){
        val device=l[key]
        val server=r[key]
        val deleted=SyncEntry(key,null)
        val previous=base?.markers?.get(key)
        if(device==server){if(device!=null)result+=device;else if(previous!=null)result+=deleted;continue}
        if(reset&&device!=null){
            conflicts+=SyncConflict(key,device,server?:deleted);continue
        }
        if(previous==null){
            when{
                device==null->result+=requireNotNull(server)
                server==null->result+=device
                else->conflicts+=SyncConflict(key,device,server)
            }
        }else{
            val left=device?:deleted
            val right=server?:deleted
            when{
                left.marker==right.marker->result+=left
                left.marker==previous->result+=right
                right.marker==previous->result+=left
                else->conflicts+=SyncConflict(key,left,right)
            }
        }
    }
    return SyncPreview(local,remote,result,conflicts)
}
