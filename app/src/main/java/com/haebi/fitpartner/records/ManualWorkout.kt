package com.haebi.fitpartner.records

import com.haebi.fitpartner.report.WorkoutFact
import com.haebi.fitpartner.report.WorkoutOutcome
import com.haebi.fitpartner.session.SetResult
import java.time.LocalDate
import java.time.ZoneId
import org.json.JSONArray
import org.json.JSONObject

/** User-reported completed work, not a recommended plan or an AI/sensor assessment. */
data class ManualWorkout(
    val id:String,val date:LocalDate,val zone:String,val exercise:String,
    val plannedSets:Int,val sets:List<SetResult>,val outcome:WorkoutOutcome
){
    init{
        require(id.matches(Regex("[a-zA-Z0-9_-]{8,80}")))
        ZoneId.of(zone)
        require(exercise.isNotBlank()&&exercise.length<=80&&exercise.none{it.isISOControl()})
        require(plannedSets in 1..32&&sets.size<=plannedSets)
        require(outcome!=WorkoutOutcome.COMPLETE||sets.size==plannedSets)
        require(outcome!=WorkoutOutcome.PARTIAL||sets.size in 1 until plannedSets)
    }
    fun fact():WorkoutFact{
        val volumes=sets.mapNotNull{s->s.weightDeciKg?.let{it.toLong()*s.reps}}
        return WorkoutFact(id,date,null,plannedSets,sets.size,outcome,volumes.takeIf{it.isNotEmpty()}?.sum())
    }
}

internal object ManualWorkoutCodec{
    fun encode(v:ManualWorkout):String=JSONObject()
        .put("schema",1).put("id",v.id).put("date",v.date.toString()).put("zone",v.zone)
        .put("exercise",v.exercise).put("plannedSets",v.plannedSets).put("outcome",v.outcome.name)
        .put("sets",JSONArray().apply{v.sets.forEach{s->put(JSONObject().put("reps",s.reps)
            .put("weight",s.weightDeciKg?:JSONObject.NULL).put("rpe",s.rpe?:JSONObject.NULL))}}).toString()
    fun decode(raw:String):ManualWorkout{
        val j=JSONObject(raw);require(j.getInt("schema")==1)
        val a=j.getJSONArray("sets");require(a.length()<=32)
        val sets=(0 until a.length()).map{a.getJSONObject(it).let{s->
            SetResult(s.getInt("reps"),if(s.isNull("weight"))null else s.getInt("weight"),if(s.isNull("rpe"))null else s.getInt("rpe"))}}
        return ManualWorkout(j.getString("id"),LocalDate.parse(j.getString("date")),j.getString("zone"),
            j.getString("exercise"),j.getInt("plannedSets"),sets,WorkoutOutcome.valueOf(j.getString("outcome")))
    }
}
