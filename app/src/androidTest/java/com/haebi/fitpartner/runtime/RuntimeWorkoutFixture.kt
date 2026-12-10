package com.haebi.fitpartner.runtime

import com.haebi.fitpartner.catalog.*
import com.haebi.fitpartner.session.*
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate

internal object RuntimeWorkoutFixture{
    val zone="Asia/Seoul"
    fun catalog(ready:Boolean=true)=ExerciseCatalog(1,"fixture-runtime-catalog",ready,setOf("shoulder","knee"),setOf("fixture"),
        (0 until 50).map{i->
            ExerciseRecord("fixture-$i","합성 종목 $i",listOf("fixture $i"),
                when(i){0->"horizontal_push";1->"horizontal_pull";2->"hinge";else->"squat"},
                setOf("fixture"),emptySet(),Difficulty.BEGINNER,listOf("합성 검수 안내 $i"),"합성 호흡",
                listOf("합성 주의"),setOf("shoulder"),emptyList(),setOf("fixture"),
                if(ready)"approved" else "pending",if(ready)"2026-12-10" else null,if(ready)"SYNTHETIC TEST ONLY" else null)
        })
    fun plan(date:LocalDate)=RuntimeWorkoutPlan("fixture-runtime-plan","fixture-runtime-catalog",(0L..6L).map{offset->
        val active=offset in setOf(0L,2L,4L)
        RuntimePlanDay(date.plusDays(offset),active,if(active)(0..2).map{i->
            RuntimePlanExercise("fixture-$i",2,8,10,90,listOf("fixture-$i:cue:1"),5)
        }else emptyList())
    })
    fun verified(date:LocalDate)=VerifiedWorkoutDay.prepare(plan(date),date,catalog(),
        ExerciseContext(emptySet(),Difficulty.BEGINNER,emptySet(),false))
    fun json(date:LocalDate):JSONObject{
        val p=plan(date)
        return JSONObject().put("schemaVersion",1).put("planId",p.planId)
            .put("rationale","Reviewed catalog selection with fixed conservative training limits.")
            .put("warnings",JSONArray()).put("days",JSONArray().apply{
                p.days.forEach{d->put(JSONObject().put("date",d.date.toString()).put("type",if(d.workout)"workout" else "rest")
                    .put("exercises",JSONArray().apply{d.exercises.forEach{e->put(JSONObject().put("exerciseId",e.exerciseId)
                        .put("sets",e.sets).put("repRange",JSONArray(listOf(e.minReps,e.maxReps)))
                        .put("restSec",e.restSeconds).put("cueIds",JSONArray(e.cueIds)).put("targetRpe",e.targetRpe))}}))}
            })
    }
}
