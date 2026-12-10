package com.haebi.fitpartner.records

import android.content.Context
import com.haebi.fitpartner.health.*
import com.haebi.fitpartner.report.*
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
    val workouts:List<RecordValue<ManualWorkout>>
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
        check(j.getInt("schema")==1&&j.getString("kind") in setOf("checkin","meal","workout"))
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
    suspend fun saveCheckIn(expected:RecordVersion?,value:DailyCheckIn):RecordVersion=operation(true){
        put(it,"checkin",value.date.toString(),expected,HealthSnapshot.encode(value))
    }
    suspend fun saveMeal(expected:RecordVersion?,value:MealRecord):RecordVersion=operation(true){
        // This entry point is manual only. Never label user-supplied values as provider estimates.
        require(value.nutrition==null||value.nutrition.originalSource==NutritionSource.USER_ENTERED)
        require(value.foodName.none{it.isISOControl()})
        put(it,"meal",value.id,expected,HealthSnapshot.encode(value))
    }
    suspend fun saveWorkout(expected:RecordVersion?,value:ManualWorkout):RecordVersion=operation(true){
        put(it,"workout",value.id,expected,ManualWorkoutCodec.encode(value))
    }
    suspend fun remove(kind:String,id:String,expected:RecordVersion)=operation(false){dao->
        require(kind in setOf("checkin","meal","workout")&&expected.revision>0)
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
    suspend fun overview(day:LocalDate,period:ReportPeriod,asOf:LocalDate):RecordOverview=operation(true){dao->
        require(!day.isAfter(asOf))
        val entries=all(dao)
        val checks=entries.filter{it.kind=="checkin"}.map{e->RecordValue(RecordVersion(e.row.slot,e.row.revision),HealthSnapshot.checkIn(e.value).also{check(it.date.toString()==e.id)})}
        val meals=entries.filter{it.kind=="meal"}.map{e->RecordValue(RecordVersion(e.row.slot,e.row.revision),HealthSnapshot.meal(e.value).also{check(it.id==e.id)})}
        val workouts=entries.filter{it.kind=="workout"}.map{e->RecordValue(RecordVersion(e.row.slot,e.row.revision),ManualWorkoutCodec.decode(e.value).also{check(it.id==e.id)})}
        val window=ReportWindow.of(period,day)
        val report=ReportAggregator.calculate(window,asOf,null,
            workouts.map{it.value.fact()},checks.map{it.value.let{v->CheckInFact(v.date,v.weightGrams,v.sleepMinutes,v.waterMl,v.condition)}},
            meals.map{it.value.let{v->MealFact(v.id,v.date,v.nutrition?.effective?.energyKcal,v.nutrition?.source==NutritionSource.AI_ESTIMATE)}})
        RecordOverview(RecordDay(checks.singleOrNull{it.value.date==day},
            meals.filter{it.value.date==day}.sortedBy{it.value.id},
            workouts.filter{it.value.date==day}.sortedBy{it.value.id}),report)
    }
    private companion object{val lock=Any();const val MAX_ROWS=5000;const val MAX_BYTES=8L*1024*1024}
}
