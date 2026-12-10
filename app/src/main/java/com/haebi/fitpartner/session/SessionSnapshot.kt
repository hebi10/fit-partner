package com.haebi.fitpartner.session

import org.json.JSONArray
import org.json.JSONObject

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
