package com.haebi.fitpartner.session

import com.haebi.fitpartner.catalog.ExerciseCatalog
import com.haebi.fitpartner.catalog.ExerciseContext
import java.time.LocalDate

/** FP-07D v1 plan projection. Only the reviewed catalog supplies spoken guidance. */
data class RuntimePlanExercise(
    val exerciseId: String,
    val sets: Int,
    val minReps: Int,
    val maxReps: Int,
    val restSeconds: Int,
    val cueIds: List<String>,
    val targetRpe: Int
) {
    init {
        require(exerciseId.matches(Regex("[a-z0-9]+(?:-[a-z0-9]+)*")))
        // These exact initial server limits are deliberate. Future reviewed versions need a new contract.
        require(sets == 2 && minReps == 8 && maxReps == 10 && restSeconds == 90 && targetRpe == 5)
        require(cueIds == listOf(exerciseId + ":cue:1"))
    }
}

data class RuntimePlanDay(val date: LocalDate, val workout: Boolean, val exercises: List<RuntimePlanExercise>) {
    init {
        require(if (workout) exercises.size == 3 && exercises.map { it.exerciseId }.distinct().size == 3 else exercises.isEmpty())
    }
}

data class RuntimeWorkoutPlan(val planId: String, val catalogVersion: String, val days: List<RuntimePlanDay>) {
    init {
        require(planId.matches(Regex("[A-Za-z0-9_-]{8,80}")))
        require(catalogVersion.isNotBlank() && catalogVersion.length <= 100)
        require(days.size == 7 && days.count { it.workout } in 3..4)
        require(days.map { it.date } == (0L..6L).map { days.first().date.plusDays(it) })
    }
}

/** Not a medical assessment or sensor-derived form check. Never expose an unreviewed exercise. */
data class VerifiedExercise internal constructor(
    val plan: RuntimePlanExercise,
    val name: String,
    val cue: String
)

class VerifiedWorkoutDay private constructor(
    val date: LocalDate,
    val sessionPlan: SessionPlan,
    private val exercises: List<VerifiedExercise>
) {
    fun exerciseAt(index: Int): VerifiedExercise? = exercises.getOrNull(index)

    fun message(cue: Cue, state: SessionState): String {
        // Safety stop must not depend on any remaining exercise or plan lookup.
        if (cue == Cue.STOP) return "운동을 중단하세요. 통증이나 이상 증상이 있으면 적절한 도움을 받으세요."
        require(state.plan == sessionPlan)
        val exercise = exerciseAt(state.exerciseIndex)
        return when (cue) {
            Cue.WARMUP -> "준비 운동 단계입니다. 무리하지 말고 몸 상태를 확인하세요."
            Cue.EXERCISE_INTRO, Cue.REST_FINISHED -> {
                val current = requireNotNull(exercise)
                current.name + ". " + state.setNumber + "번째 세트입니다. " + current.cue +
                    " 몸 상태를 확인한 뒤 직접 시작하세요."
            }
            Cue.SET_START -> {
                val current = requireNotNull(exercise)
                current.name + ". " + current.plan.minReps + "회에서 " + current.plan.maxReps +
                    "회가 계획된 세트입니다. 무리하지 말고 불편하면 중단하세요."
            }
            Cue.REST_START -> "휴식 시간입니다. 화면에서 남은 시간을 확인하세요."
            Cue.PAUSED -> "일시정지했습니다."
            Cue.RECOVERY_REQUIRED -> "안전 확인 후 다시 시작하세요."
            Cue.COOLDOWN -> "정리 운동 단계입니다. 몸 상태를 확인하세요."
            Cue.COMPLETE -> "계획의 운동 진행을 마쳤습니다."
            Cue.ABORTED -> "운동을 종료했습니다."
            Cue.STOP -> error("handled above")
        }
    }

    companion object {
        fun prepare(
            plan: RuntimeWorkoutPlan,
            date: LocalDate,
            catalog: ExerciseCatalog,
            context: ExerciseContext
        ): VerifiedWorkoutDay {
            val day = plan.days.single { it.date == date && it.workout }
            return verify(plan.planId+"-"+date,plan.catalogVersion,date,day.exercises,catalog,context)
        }

        /** Existing encrypted session, revalidated against the current reviewed catalog and restrictions. */
        internal fun recover(date:LocalDate,stored:SessionPlan,catalog:ExerciseCatalog,context:ExerciseContext):VerifiedWorkoutDay{
            require(stored.id.endsWith("-"+date)&&stored.id.removeSuffix("-"+date).matches(Regex("[A-Za-z0-9_-]{8,80}")))
            require(stored.exercises.size==3)
            val exercises=stored.exercises.map{e->
                RuntimePlanExercise(e.id,e.sets,8,10,e.restSeconds,listOf(e.id+":cue:1"),5)
            }
            return verify(stored.id,stored.catalogVersion,date,exercises,catalog,context).also{require(it.sessionPlan==stored)}
        }

        private fun verify(id:String,version:String,date:LocalDate,items:List<RuntimePlanExercise>,
            catalog:ExerciseCatalog,context:ExerciseContext):VerifiedWorkoutDay{
            require(catalog.releaseReady && catalog.catalogVersion == version)
            require(context.activeSymptoms == false && items.size==3)
            val groups = listOf(
                setOf("horizontal_push", "vertical_push"),
                setOf("horizontal_pull", "vertical_pull"),
                setOf("squat", "lunge", "hinge", "hip_extension")
            )
            val verified = items.mapIndexed { index, item ->
                val record = requireNotNull(catalog.guidance(item.exerciseId, context))
                require(record.movement in groups[index])
                require(item.cueIds == listOf(record.id + ":cue:1"))
                VerifiedExercise(item.copy(cueIds = item.cueIds.toList()), record.name, record.cues.first())
            }
            val sessionPlan = SessionPlan(id, version,
                verified.map { PlannedExercise(it.plan.exerciseId, it.plan.sets, it.plan.restSeconds) })
            return VerifiedWorkoutDay(date, sessionPlan, verified.toList())
        }
    }
}
