package com.haebi.fitpartner.records

import android.content.Context
import com.haebi.fitpartner.health.*
import com.haebi.fitpartner.report.*
import com.haebi.fitpartner.session.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.time.LocalDate
import java.util.UUID
import java.util.concurrent.Callable

internal data class RecordVersion(val slot:String,val revision:Long)
internal data class RecordValue<T>(val version:RecordVersion,val value:T)
internal data class RecordDay(
    val checkIn:RecordValue<DailyCheckIn>?,
    val meals:List<RecordValue<MealRecord>>,
    val workouts:List<RecordValue<ManualWorkout>>,
    val guidedSessions:List<RecordValue<GuidedSessionRecord>> = emptyList()
)
internal data class RecordOverview(val day:RecordDay,val report:ReportMetrics)
internal class RecordConflict:IllegalStateException("Record changed; reload required")

/** Verified runtime session supplies access. No UID from form fields. No AI/paid entitlement dependency.
 * Deletion is permitted after health consent withdrawal, but only for the currently verified owner.
 * All DB work serialized in-process and transactional, with authenticated encryption before SQL writes.
 */
internal class RuntimeRecordRepository(context:Context,private val uid:String,private val currentUid:()->String?,
    private val healthAllowed:()->Boolean){
    private val ctx=context.applicationContext
    private val owner=accountHash(uid)
    private val cipher=RecordCipher(owner)
    private data class Entry(val row:PrivateRecordRow,val kind:String,val id:String,val value:String)
    private fun authorize(read:Boolean){
        check(currentUid()==uid){"Account session changed"}
        if(read)check(healthAllowed()){"Health consent required"}
    }
    private fun decode(row:PrivateRecordRow):Entry{
        val j=JSONObject(cipher.decrypt(row))
        check(j.getInt("schema")==1&&j.getString("kind") in setOf("checkin","meal","workout","session","report-selection","plan-cache","report-archive","sync-meta"))
        return Entry(row,j.getString("kind"),j.getString("id"),j.getString("value"))
    }
    private fun all(dao:PrivateRecordDao):List<Entry>{
        check(dao.count(owner)<=MAX_ROWS&&dao.bytes(owner)<=MAX_BYTES)
        val rows=dao.all(owner)
        val entries=rows.map(::decode)
        check(entries.map{it.kind to it.id}.distinct().size==entries.size)
        return entries
    }
    private suspend fun <T> operation(read:Boolean,block:(PrivateRecordDao)->T):T=withContext(Dispatchers.IO){
        synchronized(lock){
            authorize(read)
            val db=RuntimeRecordDb.open(ctx)
            try{
                val value=db.runInTransaction(Callable{authorize(read);block(db.rows()).also{authorize(read)}})
                authorize(read);value
            }finally{db.close()}
        }
    }
    private fun put(dao:PrivateRecordDao,kind:String,id:String,expected:RecordVersion?,value:String):RecordVersion{
        val current=all(dao).singleOrNull{it.kind==kind&&it.id==id}
        return putKnown(dao,kind,id,current,expected,value)
    }
    private fun putKnown(dao:PrivateRecordDao,kind:String,id:String,current:Entry?,expected:RecordVersion?,value:String):RecordVersion{
        val previous=current?.row?.let{RecordVersion(it.slot,it.revision)}
        if(previous!=expected)throw RecordConflict()
        val revision=previous?.revision?:0L
        require(revision in 0 until 1_000_000_000_000L)
        if(current==null)check(dao.count(owner)<MAX_ROWS){"Local record capacity reached"}
        val slot=current?.row?.slot?:UUID.randomUUID().toString()
        val next=revision+1
        val raw=JSONObject().put("schema",1).put("kind",kind).put("id",id).put("value",value).toString()
        val protected=cipher.encrypt(slot,next,raw,dao.count(owner)==0)
        check(dao.bytes(owner)-(current?.row?.encrypted?.size?:0)+protected.size<=MAX_BYTES){"Local record capacity reached"}
        if(current==null)dao.insert(PrivateRecordRow(owner,slot,next,protected))
        else if(dao.replace(owner,slot,revision,next,protected)!=1)throw RecordConflict()
        return RecordVersion(slot,next)
    }
    suspend fun cachedPlan():CachedWorkoutPlan?=operation(true){dao->
        all(dao).singleOrNull{it.kind=="plan-cache"&&it.id=="current"}?.let{CachedWorkoutPlan.decode(it.value)}
    }
    suspend fun cachePlan(value:CachedWorkoutPlan)=operation(true){dao->
        val current=all(dao).singleOrNull{it.kind=="plan-cache"&&it.id=="current"}
        if(current?.let{CachedWorkoutPlan.decode(it.value)}!=value){
            put(dao,"plan-cache","current",current?.let{RecordVersion(it.row.slot,it.row.revision)},value.encode())
        }
        Unit
    }
    suspend fun clearCachedPlan()=operation(false){dao->
        val current=all(dao).singleOrNull{it.kind=="plan-cache"&&it.id=="current"}
        if(current!=null&&dao.remove(owner,current.row.slot,current.row.revision)!=1)throw RecordConflict()
    }
    suspend fun saveCheckIn(expected:RecordVersion?,value:DailyCheckIn):RecordVersion=operation(true){
        put(it,"checkin",value.date.toString(),expected,HealthSnapshot.encode(value))
    }
    suspend fun saveMeal(expected:RecordVersion?,value:MealRecord):RecordVersion=operation(true){
        // New estimates enter through explicit confirmation only. Manual corrections preserve the original range.
        val n=value.nutrition
        val prior=if(expected==null)null else all(it).singleOrNull{e->e.kind=="meal"&&e.id==value.id}
        val previousNutrition=prior?.let{e->HealthSnapshot.meal(e.value).nutrition}
        if(previousNutrition?.originalSource==NutritionSource.AI_ESTIMATE)require(n?.originalSource==NutritionSource.AI_ESTIMATE)
        if(n?.originalSource==NutritionSource.AI_ESTIMATE){
            val original=HealthSnapshot.meal((prior?:throw RecordConflict()).value)
            val previous=requireNotNull(original.nutrition)
            require(original.foodName==value.foodName&&original.amountGrams==value.amountGrams)
            require(previous.originalSource==NutritionSource.AI_ESTIMATE&&
                previous.original==n.original&&previous.estimateRange==n.estimateRange)
        }else require(n==null||n.originalSource==NutritionSource.USER_ENTERED)
        require(value.foodName.none{it.isISOControl()})
        put(it,"meal",value.id,expected,HealthSnapshot.encode(value))
    }
    suspend fun saveConfirmedEstimate(value:MealRecord):RecordVersion=operation(true){
        require(value.foodName.none{it.isISOControl()}&&value.amountGrams!=null&&value.amountGrams in 1..2000)
        val n=requireNotNull(value.nutrition)
        require(n.originalSource==NutritionSource.AI_ESTIMATE&&n.estimateRange!=null&&n.correction==null)
        put(it,"meal",value.id,null,HealthSnapshot.encode(value))
    }
    /** Photo estimates refer to the visible portion; measured grams may be unknown. */
    suspend fun saveConfirmedPhotoEstimate(value:MealRecord):RecordVersion=operation(true){
        require(value.foodName.none{it.isISOControl()}&&(value.amountGrams==null||value.amountGrams in 1..2000))
        val n=requireNotNull(value.nutrition)
        require(n.originalSource==NutritionSource.AI_ESTIMATE&&n.estimateRange!=null&&n.correction==null)
        put(it,"meal",value.id,null,HealthSnapshot.encode(value))
    }
    suspend fun reportSelection(period:String):RecordValue<SavedReportSelection>?=operation(true){dao->
        all(dao).singleOrNull{it.kind=="report-selection"&&it.id==period}?.let{entry->
            val value=SavedReportSelection.decode(entry.value)
            check(value.periodKey==entry.id)
            RecordValue(RecordVersion(entry.row.slot,entry.row.revision),value)
        }
    }
    suspend fun saveReportSelection(expected:RecordVersion?,value:SavedReportSelection):RecordVersion=operation(true){
        put(it,"report-selection",value.periodKey,expected,value.encode())
    }
    suspend fun saveWorkout(expected:RecordVersion?,value:ManualWorkout):RecordVersion=operation(true){
        put(it,"workout",value.id,expected,ManualWorkoutCodec.encode(value))
    }
    private fun guided(dao:PrivateRecordDao):List<RecordValue<GuidedSessionRecord>> =
        all(dao).filter{it.kind=="session"}.map{entry->
            val value=GuidedSessionCodec.decode(entry.value)
            check(value.state.plan.id==entry.id)
            RecordValue(RecordVersion(entry.row.slot,entry.row.revision),value)
        }
    private fun isUnfinished(value:GuidedSessionRecord)=!value.state.terminal&&value.state.phase!=Phase.IDLE
    suspend fun unfinishedSessions():List<RecordValue<GuidedSessionRecord>> = operation(true){dao->
        guided(dao).filter{isUnfinished(it.value)}.sortedWith(compareByDescending<RecordValue<GuidedSessionRecord>>{it.value.date}.thenBy{it.value.state.sessionId})
    }
    /** End an old or no-longer-verifiable session without deleting any completed set. */
    suspend fun finishInterrupted(expected:RecordValue<GuidedSessionRecord>,now:ClockReading):RecordValue<GuidedSessionRecord> = operation(true){dao->
        val prior=guided(dao).singleOrNull{it.value.state.plan.id==expected.value.state.plan.id}?:throw RecordConflict()
        if(prior.version!=expected.version||prior.value.state.revision!=expected.value.state.revision||
            prior.value.state.sessionId!=expected.value.state.sessionId||!isUnfinished(prior.value))throw RecordConflict()
        val transition=SessionEngine.reduce(prior.value.state,SessionAction.Abort,prior.value.state.revision,now)
        check(transition.rejection==null&&transition.state.phase==Phase.ABORTED)
        val value=prior.value.copy(state=transition.state)
        RecordValue(put(dao,"session",value.state.plan.id,prior.version,GuidedSessionCodec.encode(value)),value)
    }
    /** One durable session per verified plan/day. On reopening, an unfinished set is not credited. */
    suspend fun openGuidedSession(day:VerifiedWorkoutDay,zone:String,now:ClockReading):RecordValue<GuidedSessionRecord> = operation(true){dao->
        val sessions=guided(dao)
        val existing=sessions.singleOrNull{it.value.state.plan.id==day.sessionPlan.id}
        if(existing==null||existing.value.state.phase==Phase.IDLE)
            check(sessions.none{isUnfinished(it.value)&&it.value.state.plan.id!=day.sessionPlan.id}){"Finish or resume the existing session first"}
        if(existing!=null){
            check(existing.value.state.plan==day.sessionPlan&&existing.value.date==day.date&&existing.value.zone==zone)
            val prior=existing.value.state
            if(prior.terminal||prior.phase==Phase.IDLE)existing
            else{
                val recovered=SessionEngine.reduce(prior,SessionAction.Recover,prior.revision,now)
                check(recovered.rejection==null)
                val value=existing.value.copy(state=recovered.state)
                RecordValue(put(dao,"session",day.sessionPlan.id,existing.version,GuidedSessionCodec.encode(value)),value)
            }
        }else{
            val value=GuidedSessionRecord(day.date,zone,SessionState.create(UUID.randomUUID().toString(),day.sessionPlan))
            RecordValue(put(dao,"session",day.sessionPlan.id,null,GuidedSessionCodec.encode(value)),value)
        }
    }
    suspend fun dispatchGuidedSession(day:VerifiedWorkoutDay,expected:RecordValue<GuidedSessionRecord>,action:SessionAction,now:ClockReading):GuidedTransition = operation(true){dao->
        val sessions=guided(dao)
        val current=sessions.singleOrNull{it.value.state.plan.id==day.sessionPlan.id}?:throw RecordConflict()
        if(action is SessionAction.Start)check(sessions.none{it.value.state.plan.id!=day.sessionPlan.id&&isUnfinished(it.value)}){"Another session is unfinished"}
        if(current.version!=expected.version||current.value.state.revision!=expected.value.state.revision||
            current.value.state.sessionId!=expected.value.state.sessionId)throw RecordConflict()
        check(current.value.state.plan==day.sessionPlan&&current.value.date==day.date)
        val result=SessionEngine.reduce(current.value.state,action,current.value.state.revision,now)
        if(result.state.revision==current.value.state.revision)GuidedTransition(current,result)
        else{
            val value=current.value.copy(state=result.state)
            val version=put(dao,"session",day.sessionPlan.id,current.version,GuidedSessionCodec.encode(value))
            GuidedTransition(RecordValue(version,value),result)
        }
    }
    suspend fun remove(kind:String,id:String,expected:RecordVersion)=operation(false){dao->
        require(kind in setOf("checkin","meal","workout","session","report-selection","report-archive")&&expected.revision>0)
        val entry=all(dao).singleOrNull{it.kind==kind&&it.id==id}?:throw RecordConflict()
        if(RecordVersion(entry.row.slot,entry.row.revision)!=expected||dao.remove(owner,entry.row.slot,expected.revision)!=1)throw RecordConflict()
    }
    /** Whole-account local purge also works if encrypted records cannot be decoded.
     * First delete the owner's key. If SQL deletion fails, rows remain unreadable and purge may be retried.
     * Does not delete remote account/profile/photos.
     */
    suspend fun purge()=operation(false){dao->
        cipher.destroyKey()
        dao.purge(owner)
        check(dao.count(owner)==0)
    }
    /** User-requested device-only export. Includes unfinished sessions, excludes sync metadata
     * and cached plans. No server call or paid entitlement; ownership and health-read guard remain.
     */
    suspend fun exportDeviceRecords():ByteArray=operation(true){dao->
        val records=org.json.JSONArray()
        all(dao).filter{it.kind in setOf("checkin","meal","workout","session","report-selection","report-archive")}
            .sortedWith(compareBy<Entry>{it.kind}.thenBy{it.id}).forEach{entry->
                records.put(JSONObject().put("kind",entry.kind).put("id",entry.id)
                    .put("value",JSONObject(entry.value)))
            }
        JSONObject().put("schema",1).put("scope","device-records")
            .put("exportedAt",java.time.Instant.now().toString()).put("records",records)
            .toString().toByteArray(Charsets.UTF_8)
    }
    suspend fun overview(day:LocalDate,period:ReportPeriod,asOf:LocalDate):RecordOverview=operation(true){dao->overviewOf(all(dao),day,period,asOf)}
    private fun overviewOf(entries:List<Entry>,day:LocalDate,period:ReportPeriod,asOf:LocalDate):RecordOverview{
        require(!day.isAfter(asOf))
        val checks=entries.filter{it.kind=="checkin"}.map{e->RecordValue(RecordVersion(e.row.slot,e.row.revision),HealthSnapshot.checkIn(e.value).also{check(it.date.toString()==e.id)})}
        val meals=entries.filter{it.kind=="meal"}.map{e->RecordValue(RecordVersion(e.row.slot,e.row.revision),HealthSnapshot.meal(e.value).also{check(it.id==e.id)})}
        val workouts=entries.filter{it.kind=="workout"}.map{e->RecordValue(RecordVersion(e.row.slot,e.row.revision),ManualWorkoutCodec.decode(e.value).also{check(it.id==e.id)})}
        val sessions=entries.filter{it.kind=="session"}.map{e->RecordValue(RecordVersion(e.row.slot,e.row.revision),GuidedSessionCodec.decode(e.value).also{check(it.state.plan.id==e.id)})}
        val window=ReportWindow.of(period,day)
        // A denominator is known only if the validated saved plan covers the entire measured window.
        val plan=entries.singleOrNull{it.kind=="plan-cache"&&it.id=="current"}?.let{CachedWorkoutPlan.decode(it.value).plan}
        val plans=plan?.takeIf{window.start>=it.days.first().date&&minOf(asOf,window.end)<=it.days.last().date}
            ?.let{p->p.days.filter{it.workout}.map{PlannedDay(p.planId+"-"+it.date,it.date)}}
        val report=ReportAggregator.calculate(window,asOf,plans,
            workouts.map{it.value.fact()}+sessions.mapNotNull{it.value.fact()},checks.map{it.value.let{v->CheckInFact(v.date,v.weightGrams,v.sleepMinutes,v.waterMl,v.condition)}},
            meals.map{it.value.let{v->MealFact(v.id,v.date,v.nutrition?.effective?.energyKcal,v.nutrition?.source==NutritionSource.AI_ESTIMATE)}})
        return RecordOverview(RecordDay(checks.singleOrNull{it.value.date==day},
            meals.filter{it.value.date==day}.sortedBy{it.value.id},
            workouts.filter{it.value.date==day}.sortedBy{it.value.id},
            sessions.filter{it.value.date==day}.sortedBy{it.value.state.sessionId}),report)
    }
    suspend fun archiveReport(metrics:ReportMetrics):RecordValue<ArchivedRuntimeReport> = operation(true){dao->
        val entries=all(dao)
        val fresh=overviewOf(entries,metrics.window.start,metrics.window.period,metrics.asOf).report
        check(fresh==metrics){"Records changed; refresh report"}
        val archive=ArchivedRuntimeReport(fresh)
        val prior=entries.singleOrNull{it.kind=="report-archive"&&it.id==archive.id}
        val version=if(prior!=null){check(ArchivedRuntimeReport.decode(prior.value)==archive);RecordVersion(prior.row.slot,prior.row.revision)}
            else putKnown(dao,"report-archive",archive.id,null,null,archive.encode())
        RecordValue(version,archive)
    }
    suspend fun reportHistory(window:ReportWindow):List<RecordValue<ArchivedRuntimeReport>> = operation(true){dao->
        all(dao).filter{it.kind=="report-archive"}.map{entry->
            val v=ArchivedRuntimeReport.decode(entry.value);check(v.id==entry.id)
            RecordValue(RecordVersion(entry.row.slot,entry.row.revision),v)
        }.filter{it.value.metrics.window==window}.sortedWith(compareByDescending<RecordValue<ArchivedRuntimeReport>>{it.value.metrics.asOf}.thenBy{it.value.id})
    }
    private fun syncBundle(entries:List<Entry>):SyncBundle{
        val records=entries.filter{it.kind in syncKinds}.mapNotNull{entry->
            if(entry.kind=="session"){
                val value=GuidedSessionCodec.decode(entry.value)
                check(value.state.terminal||value.state.phase==Phase.IDLE){"Finish the active workout before syncing"}
                if(!value.state.terminal)return@mapNotNull null
            }
            SyncEntry.checked(SyncKey(entry.kind,entry.id),entry.value)
        }
        return SyncBundle(records)
    }
    private fun baseline(entries:List<Entry>):SyncBaseline?{
        val rows=entries.filter{it.kind=="sync-meta"}
        if(rows.isEmpty())return null
        val head=JSONObject(rows.single{it.id=="head"}.value)
        require(head.keys().asSequence().toSet()==setOf("schema","revision","epoch","chunks")&&head.getInt("schema")==1)
        val count=head.getInt("chunks");require(count in 0..((MAX_SYNC_ENTRIES+39)/40)&&rows.size==count+1)
        val marks=mutableMapOf<SyncKey,String>()
        for(i in 0 until count){
            val a=org.json.JSONArray(rows.single{it.id=="chunk-$i"}.value);require(a.length() in 1..40)
            for(j in 0 until a.length()){
                val item=a.getJSONObject(j);require(item.keys().asSequence().toSet()==setOf("kind","id","marker"))
                require(marks.put(SyncKey(item.getString("kind"),item.getString("id")),item.getString("marker"))==null)
            }
        }
        return SyncBaseline(head.getLong("revision"),head.getLong("epoch"),marks)
    }
    private fun writeBaseline(dao:PrivateRecordDao,old:List<Entry>,meta:SyncMetadata,value:SyncBundle){
        val rows=old.filter{it.kind=="sync-meta"}.associateBy{it.id}
        val chunks=value.entries.chunked(40)
        fun save(id:String,raw:String){
            val prior=rows[id]
            if(prior?.value!=raw)putKnown(dao,"sync-meta",id,prior,prior?.let{RecordVersion(it.row.slot,it.row.revision)},raw)
        }
        save("head",JSONObject().put("schema",1).put("revision",meta.revision).put("epoch",meta.epoch).put("chunks",chunks.size).toString())
        chunks.forEachIndexed{i,items->
            save("chunk-$i",org.json.JSONArray().apply{items.forEach{e->put(JSONObject().put("kind",e.key.kind).put("id",e.key.id).put("marker",e.marker))}}.toString())
        }
        rows.values.filter{it.id!="head"&&it.id !in chunks.indices.map{i->"chunk-$i"}}.forEach{e->
            if(dao.remove(owner,e.row.slot,e.row.revision)!=1)throw RecordConflict()
        }
    }
    suspend fun localSyncSnapshot():LocalSyncSnapshot=operation(true){dao->
        val entries=all(dao);LocalSyncSnapshot(syncBundle(entries),baseline(entries))
    }
    suspend fun clearSyncBaseline()=operation(false){dao->
        all(dao).filter{it.kind=="sync-meta"}.forEach{e->if(dao.remove(owner,e.row.slot,e.row.revision)!=1)throw RecordConflict()}
    }
    /** Local application is one transaction; CAS compares the entire previewed local state.
     * A stale device never overwrites a newer local edit, even after remote success.
     */
    suspend fun applySync(expected:LocalSyncSnapshot,meta:SyncMetadata,desired:SyncBundle)=operation(true){dao->
        require(meta.consent&&meta.count==desired.entries.size&&meta.exists)
        require(desired.entries.all{SyncEntry.checked(it.key,it.value)==it})
        val entries=all(dao)
        if(LocalSyncSnapshot(syncBundle(entries),baseline(entries))!=expected)throw RecordConflict()
        val prior=entries.filter{it.kind in syncKinds}.associateBy{SyncKey(it.kind,it.id)}
        val wanted=desired.entries.associateBy{it.key}
        val current=expected.bundle.entries.associateBy{it.key}
        for((key,old) in prior){
            // An idle placeholder does not carry performed work and is not exported.
            if(key !in current&&key !in wanted)continue
            if(wanted[key]?.value==null){
                if(dao.remove(owner,old.row.slot,old.row.revision)!=1)throw RecordConflict()
            }
        }
        for(e in desired.live){
            val value=requireNotNull(e.value)
            if(current[e.key]?.value==value)continue
            val old=prior[e.key]
            putKnown(dao,e.key.kind,e.key.id,old,old?.let{RecordVersion(it.row.slot,it.row.revision)},value)
        }
        writeBaseline(dao,entries,meta,desired)
        check(syncBundle(all(dao))==SyncBundle(desired.live))
    }
    private companion object{val lock=Any();const val MAX_ROWS=5000;const val MAX_BYTES=8L*1024*1024}
}
