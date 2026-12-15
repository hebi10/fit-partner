package com.haebi.fitpartner.records

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.haebi.fitpartner.health.DailyCheckIn
import com.haebi.fitpartner.health.HealthSnapshot
import com.haebi.fitpartner.runtime.*
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDate
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class RuntimeBulkSyncTest{
    private val uid="fixture-bulk-client"
    private fun entry(i:Int,weight:Int=71000):SyncEntry{
        val date=LocalDate.of(2017,1,1).plusDays(i.toLong())
        return SyncEntry.checked(SyncKey("checkin",date.toString()),HealthSnapshot.encode(DailyCheckIn(date,"Asia/Seoul",weightGrams=weight)))
    }
    private fun json(rows:List<SyncEntry>)=JSONArray().apply{rows.forEach{put(it.json())}}
    @Test fun pagesAndDeltaPreserveAllRecordsAndSendOnlyChanges()=runBlocking{
        val original=SyncBundle((0 until 600).map{entry(it)})
        assertFalse(legacySyncFits(original))
        val parts=syncPages(original.entries)
        assertEquals(3,parts.size)
        assertEquals(original.entries,parts.flatten())
        val old=SyncMetadata(true,1,4,0,true,600)
        val changed=entry(10,72000);val deleted=SyncEntry(entry(20).key,null)
        val target=SyncBundle(original.entries.map{when(it.key){changed.key->changed;deleted.key->deleted;else->it}}+entry(600))
        val expected=changedSyncEntries(original,target)
        assertEquals(3,expected.size)
        val writes=mutableListOf<SyncEntry>();var draft="";var partCount=0;var next=0;var committed=false
        var wrongPage=false
        fun meta()=JSONObject().put("consent",true).put("accountRevision",1).put("revision",if(committed)5 else 4)
            .put("epoch",0).put("exists",true).put("count",if(committed)601 else 600)
        fun view()=JSONObject().put("draftId",draft).put("parts",partCount).put("next",next)
        val client=RuntimeRecordSyncClient(object:RuntimeTransport{
            override suspend fun call(uid:String,route:RuntimeRoute,body:JSONObject?):JSONObject{
                assertEquals(this@RuntimeBulkSyncTest.uid,uid)
                val b=requireNotNull(body)
                return when(route){
                    RuntimeRoute.RECORDS_STATUS->meta()
                    RuntimeRoute.RECORDS_V2_MANIFEST->meta().put("pages",parts.size)
                    RuntimeRoute.RECORDS_V2_PAGE->{
                        assertEquals(4L,b.getLong("expectedRevision"));val i=b.getInt("index")
                        meta().put("index",i).put("pages",parts.size).put("entries",json(parts[i]))
                            .apply{if(wrongPage&&i==1)put("revision",5)}
                    }
                    RuntimeRoute.RECORDS_V2_BEGIN->{
                        assertEquals(4L,b.getLong("expectedRevision"));assertEquals(3,b.getInt("patchCount"));assertEquals(601,b.getInt("targetCount"))
                        draft=b.getString("requestKey");partCount=b.getInt("parts");view()
                    }
                    RuntimeRoute.RECORDS_V2_STAGE->{
                        assertEquals(draft,b.getString("draftId"));assertEquals(next,b.getInt("index"));next++
                        writes+=SyncBundle.decode(b.getJSONArray("entries")).entries;view()
                    }
                    RuntimeRoute.RECORDS_V2_COMMIT->{assertEquals(draft,b.getString("draftId"));assertEquals(expected,writes);committed=true;meta()}
                    else->error("Unexpected route")
                }
            }
        })
        wrongPage=true
        assertFalse(runCatching{client.readBulk(uid,{true})}.isSuccess)
        wrongPage=false
        val remote=client.readBulk(uid,{true})
        assertEquals(RemoteSyncSnapshot(old,original),remote)
        val result=client.writeBulk(uid,remote,target,{true})
        assertEquals(5L,result.revision);assertEquals(601,result.count);assertEquals(expected,writes)
        assertFalse(runCatching{changedSyncEntries(original,SyncBundle(original.entries.drop(1)))}.isSuccess)
        Unit
    }
    @Test fun interruptedUploadNeverCommitsAndOnlyDiscardsItsOwnDraft()=runBlocking{
        val original=SyncBundle(emptyList())
        val desired=SyncBundle((0 until 300).map{entry(it)})
        val remote=RemoteSyncSnapshot(SyncMetadata(true,1,0,0,false,0),original)
        var key="";var stage=0;var commit=0;var discard=0
        val client=RuntimeRecordSyncClient(object:RuntimeTransport{
            override suspend fun call(uid:String,route:RuntimeRoute,body:JSONObject?):JSONObject{
                val b=requireNotNull(body)
                return when(route){
                    RuntimeRoute.RECORDS_V2_BEGIN->{key=b.getString("requestKey");JSONObject().put("draftId",key).put("parts",2).put("next",0)}
                    RuntimeRoute.RECORDS_V2_STAGE->{
                        assertEquals(key,b.getString("draftId"));stage++
                        if(stage==2)throw RuntimeNetworkUnavailable()
                        JSONObject().put("draftId",key).put("parts",2).put("next",1)
                    }
                    RuntimeRoute.RECORDS_V2_COMMIT->{commit++;error("No commit")}
                    RuntimeRoute.RECORDS_V2_DISCARD->{assertEquals(key,b.getString("draftId"));discard++;JSONObject().put("discarded",true)}
                    else->error("Unexpected route")
                }
            }
        })
        assertFalse(runCatching{client.writeBulk(uid,remote,desired,{true})}.isSuccess)
        assertEquals(2,stage);assertEquals(0,commit);assertEquals(1,discard)
        Unit
    }
    @Test fun localEncryptedBaselineSupportsMoreThanLegacySevenChunks()=runBlocking{
        val ctx=InstrumentationRegistry.getInstrumentation().targetContext
        val owner="fixture-bulk-room-"+UUID.randomUUID()
        val repo=RuntimeRecordRepository(ctx,owner,{owner},{true})
        try{
            val desired=SyncBundle((0 until 300).map{entry(it)})
            val empty=repo.localSyncSnapshot()
            repo.applySync(empty,SyncMetadata(true,1,1,0,true,300),desired)
            val restored=repo.localSyncSnapshot()
            assertEquals(desired,restored.bundle)
            assertEquals(desired.markers,restored.baseline?.markers)
            assertEquals(300,restored.baseline?.markers?.size)
            val changed=desired.entries.map{if(it.key==entry(10).key)SyncEntry(it.key,null)else it}
            val result=SyncBundle(changed)
            repo.applySync(restored,SyncMetadata(true,1,2,0,true,300),result)
            val after=repo.localSyncSnapshot()
            assertEquals(299,after.bundle.entries.size)
            assertEquals("deleted",after.baseline?.markers?.get(entry(10).key))
        }finally{repo.purge()}
        Unit
    }
}
