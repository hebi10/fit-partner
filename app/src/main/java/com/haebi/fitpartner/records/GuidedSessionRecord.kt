package com.haebi.fitpartner.records

import com.haebi.fitpartner.report.WorkoutFact
import com.haebi.fitpartner.report.WorkoutOutcome
import com.haebi.fitpartner.session.*
import org.json.JSONObject
import java.time.LocalDate
import java.time.ZoneId

/** A guided session's single encrypted source of truth. No duplicate manual workout rows. */
internal data class GuidedSessionRecord(val date:LocalDate,val zone:String,val state:SessionState){
    init{
        ZoneId.of(zone)
        require(state.plan.id.endsWith("-"+date))
        require(state.plan.exercises.size==3)
        require(state.completed.size<=state.plan.exercises.sumOf{it.sets})
    }
    fun fact():WorkoutFact?{
        val total=state.plan.exercises.sumOf{it.sets}
        val count=state.completed.size
        if(count==0&&state.phase !in setOf(Phase.SAFETY_STOP,Phase.ABORTED,Phase.COMPLETE))return null
        val outcome=when{
            state.phase==Phase.SAFETY_STOP->WorkoutOutcome.SAFETY_STOP
            state.phase==Phase.ABORTED->WorkoutOutcome.ABORTED
            state.phase==Phase.COMPLETE&&count==total->WorkoutOutcome.COMPLETE
            count>0->WorkoutOutcome.PARTIAL
            else->WorkoutOutcome.ABORTED
        }
        val volume=state.completed.mapNotNull{it.result.weightDeciKg?.let{kg->kg.toLong()*it.result.reps}}
        return WorkoutFact(state.sessionId,date,state.plan.id,total,count,outcome,volume.takeIf{it.isNotEmpty()}?.sum())
    }
}
internal object GuidedSessionCodec{
    fun encode(value:GuidedSessionRecord)=JSONObject().put("schema",1).put("date",value.date.toString())
        .put("zone",value.zone).put("state",SessionSnapshot.encode(value.state)).toString()
    fun decode(raw:String):GuidedSessionRecord{
        val j=JSONObject(raw)
        require(j.getInt("schema")==1)
        return GuidedSessionRecord(LocalDate.parse(j.getString("date")),j.getString("zone"),SessionSnapshot.decode(j.getString("state")))
    }
}
internal data class GuidedTransition(val record:RecordValue<GuidedSessionRecord>,val transition:Transition)
