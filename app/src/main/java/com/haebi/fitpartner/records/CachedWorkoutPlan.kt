package com.haebi.fitpartner.records

import com.haebi.fitpartner.runtime.CurrentRuntimePlan
import com.haebi.fitpartner.runtime.RuntimePlanCodec
import com.haebi.fitpartner.session.RuntimeWorkoutPlan
import org.json.JSONObject
import java.time.ZoneId

internal data class CachedWorkoutPlan(val profileRevision:Long,val zone:String,val plan:RuntimeWorkoutPlan){
    init{require(profileRevision in 1..1_000_000_000_000L);ZoneId.of(zone)}
    fun matches(revision:Long,timezone:String)=profileRevision==revision&&zone==timezone
    fun encode()=JSONObject().put("schema",1).put("profileRevision",profileRevision)
        .put("zone",zone).put("current",RuntimePlanCodec.encodeCurrent(plan)).toString()
    companion object{
        fun decode(raw:String):CachedWorkoutPlan{
            val j=JSONObject(raw)
            require(j.keys().asSequence().toSet()==setOf("schema","profileRevision","zone","current")&&j.getInt("schema")==1)
            val revision=when(val v=j.get("profileRevision")){is Int->v.toLong();is Long->v;else->error("Invalid revision")}
            val p=RuntimePlanCodec.current(j.getJSONObject("current")) as? CurrentRuntimePlan.Ready?:error("Invalid cached plan")
            return CachedWorkoutPlan(revision,j.getString("zone"),p.plan)
        }
    }
}
