package com.haebi.fitpartner.session

import com.haebi.fitpartner.storage.DemoRecordDb
import com.haebi.fitpartner.storage.DemoRows
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.time.ZoneId

/** Debug-only Room adapter; call on an IO dispatcher, using synthetic plans. */
class RoomSessionStore(db:DemoRecordDb,owner:String):SessionStore {
    private val rows=DemoRows(db.rows(),owner,"session")
    private fun requireFixture(s:SessionState) {
        require(s.sessionId.startsWith("fixture-")&&s.plan.id.startsWith("fixture-")&&
            s.plan.exercises.all{it.id.startsWith("fixture-")})
    }
    fun create(state:SessionState, date:LocalDate=LocalDate.now(ZoneId.of("Asia/Seoul"))):Boolean {
        requireFixture(state)
        require(state.revision==0L&&state.phase==Phase.IDLE)
        return rows.insert(state.sessionId,0,date.toString(),SessionSnapshot.encode(state))
    }
    override fun load(sessionId:String):SessionState? {
        val row=rows.find(sessionId)?:return null
        return row.payload?.let{SessionSnapshot.decode(it).also{s->requireFixture(s);check(s.sessionId==sessionId&&s.revision==row.revision)}}
    }
    override fun compareAndSet(sessionId:String,expectedRevision:Long,state:SessionState):Boolean {
        requireFixture(state)
        require(state.sessionId==sessionId&&expectedRevision in 0 until Long.MAX_VALUE&&state.revision==expectedRevision+1)
        val row=rows.find(sessionId)?:return false
        val old=row.payload?.let(SessionSnapshot::decode)?:return false
        requireFixture(old)
        check(old.sessionId==sessionId&&old.revision==row.revision)
        if(old.revision!=expectedRevision)return false
        require(state.plan==old.plan)
        return rows.replace(sessionId,expectedRevision,row.dateKey,SessionSnapshot.encode(state))
    }
    fun history():List<SessionState> = rows.all().asReversed().mapNotNull{if(it.payload==null)null else load(it.recordId)}
    /** Old snapshots had an empty dateKey. Never infer a workout date from last modified time. */
    data class DatedSession(val state:SessionState,val startedOn:LocalDate?)
    fun datedHistory():List<DatedSession> = rows.all().asReversed().mapNotNull { row ->
        val raw=row.payload?:return@mapNotNull null
        val state=SessionSnapshot.decode(raw)
        requireFixture(state)
        check(state.sessionId==row.recordId&&state.revision==row.revision)
        val date=row.dateKey.takeIf{it.isNotBlank()}?.let(LocalDate::parse)
        DatedSession(state,date)
    }
    fun deleteTerminal(sessionId:String,expectedRevision:Long):Boolean{
        val row=rows.find(sessionId)?:return false
        val state=load(sessionId)?:return false
        return state.terminal&&state.revision==expectedRevision&&rows.replace(sessionId,expectedRevision,row.dateKey,null)
    }
}

internal object SessionSnapshot {
    private fun nullable(value:Any?)=value?:JSONObject.NULL
    private fun JSONObject.longOrNull(key:String)=if(isNull(key))null else getLong(key)
    private fun JSONObject.intOrNull(key:String)=if(isNull(key))null else getInt(key)
    private fun JSONObject.textOrNull(key:String)=if(isNull(key))null else getString(key)
    private fun JSONArray.objects()=(0 until length()).map{getJSONObject(it)}
    fun encode(s:SessionState):String = JSONObject().apply{
        put("schema",1);put("sessionId",s.sessionId);put("planId",s.plan.id);put("catalogVersion",s.plan.catalogVersion)
        put("exercises",JSONArray().apply{s.plan.exercises.forEach{e->put(JSONObject().put("id",e.id).put("sets",e.sets).put("rest",e.restSeconds))}})
        put("phase",s.phase.name);put("exerciseIndex",s.exerciseIndex);put("setNumber",s.setNumber);put("revision",s.revision)
        put("completed",JSONArray().apply{s.completed.forEach{c->put(JSONObject().put("id",c.id).put("exerciseId",c.exerciseId).put("number",c.setNumber)
            .put("reps",c.result.reps).put("weight",nullable(c.result.weightDeciKg)).put("rpe",nullable(c.result.rpe)))}})
        put("skipped",JSONArray(s.skipped.toList().sorted()));put("restDeadline",nullable(s.restDeadlineMs));put("restRemaining",s.restRemainingMs)
        put("restBoot",nullable(s.restBootId));put("resumePhase",nullable(s.resumePhase?.name))
    }.toString()
    fun decode(raw:String):SessionState {
        require(raw.length<=262_144)
        val j=JSONObject(raw)
        require(j.getInt("schema")==1)
        val plan=SessionPlan(j.getString("planId"),j.getString("catalogVersion"),j.getJSONArray("exercises").objects().map{
            PlannedExercise(it.getString("id"),it.getInt("sets"),it.getInt("rest"))
        })
        val initial=SessionState.create(j.getString("sessionId"),plan)
        val completed=j.getJSONArray("completed").objects().map {
            CompletedSet(it.getString("id"),it.getString("exerciseId"),it.getInt("number"),SetResult(it.getInt("reps"),it.intOrNull("weight"),it.intOrNull("rpe")))
        }
        val skip=j.getJSONArray("skipped")
        val skipped=(0 until skip.length()).map{skip.getString(it)}.toSet()
        val s=initial.copy(phase=Phase.valueOf(j.getString("phase")),exerciseIndex=j.getInt("exerciseIndex"),setNumber=j.getInt("setNumber"),
            completed=completed,skipped=skipped,revision=j.getLong("revision"),restDeadlineMs=j.longOrNull("restDeadline"),
            restRemainingMs=j.getLong("restRemaining"),restBootId=j.textOrNull("restBoot"),resumePhase=j.textOrNull("resumePhase")?.let{Phase.valueOf(it)})
        require(s.revision>=0&&s.exerciseIndex in 0..plan.exercises.size&&s.setNumber in 1..(s.exercise?.sets?:1))
        require(s.restRemainingMs in 0..300_000&&s.completed.map{it.id}.distinct().size==s.completed.size)
        require(skipped.size==skip.length()&&skipped.all{id->plan.exercises.any{it.id==id}})
        for(c in completed){
            val index=plan.exercises.indexOfFirst{it.id==c.exerciseId}
            require(index>=0&&c.setNumber in 1..plan.exercises[index].sets&&c.id=="${s.sessionId}:${index}:${c.setNumber}")
        }
        if(s.phase==Phase.REST)require(s.restDeadlineMs!=null&&s.restDeadlineMs>=0&&!s.restBootId.isNullOrBlank())
        if(s.phase==Phase.SET_ACTIVE||s.phase==Phase.INTRO)require(s.exercise!=null)
        return s
    }
}
