package com.haebi.fitpartner.runtime

import com.haebi.fitpartner.session.RuntimePlanDay
import com.haebi.fitpartner.session.RuntimePlanExercise
import com.haebi.fitpartner.session.RuntimeWorkoutPlan
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate

data class RuntimePlanRequest(
    val requestKey: String,
    val expectedProfileRevision: Long,
    val startDate: LocalDate,
    val visitOffsets: List<Int>,
    val activeSymptoms: Boolean?,
    val trialConsent: Boolean
) {
    init {
        require(requestKey.matches(Regex("[A-Za-z0-9_-]{12,80}")))
        require(expectedProfileRevision in 1..1_000_000_000_000L)
        require(visitOffsets.size in 3..4 && visitOffsets.distinct().size == visitOffsets.size && visitOffsets.all { it in 0..6 })
        require(activeSymptoms == false)
    }
}

sealed interface CurrentRuntimePlan {
    data object None : CurrentRuntimePlan
    data object ReviewRequired : CurrentRuntimePlan
    data class Ready(val plan: RuntimeWorkoutPlan) : CurrentRuntimePlan
}

data class RuntimePlanGeneration(
    val status: String,
    val replay: Boolean,
    val plan: RuntimeWorkoutPlan?,
    val trialActivated: Boolean = false,
    val trialExpiresAt: Long? = null
)

object RuntimePlanCodec {
    private fun JSONObject.requireKeys(vararg names: String) = require(keys().asSequence().toSet() == names.toSet())
    private fun JSONObject.text(key: String) = get(key) as? String ?: error("Invalid plan field")
    private fun JSONObject.flag(key: String) = get(key) as? Boolean ?: error("Invalid plan flag")
    private fun integral(value: Any): Long = when (value) {
        is Int -> value.toLong()
        is Long -> value
        else -> error("Invalid plan number")
    }
    private fun JSONObject.number(key: String): Int = integral(get(key)).also { require(it in Int.MIN_VALUE.toLong()..Int.MAX_VALUE.toLong()) }.toInt()
    private fun date(text: String) = LocalDate.parse(text).also { require(it.toString() == text) }

    fun encode(request: RuntimePlanRequest): JSONObject = JSONObject()
        .put("requestKey", request.requestKey)
        .put("expectedProfileRevision", request.expectedProfileRevision)
        .put("startDate", request.startDate.toString())
        .put("visitOffsets", JSONArray(request.visitOffsets.sorted()))
        .put("activeSymptoms", request.activeSymptoms)
        .put("trialConsent", request.trialConsent)

    private fun plan(value: JSONObject, catalogVersion: String): RuntimeWorkoutPlan {
        value.requireKeys("schemaVersion", "planId", "days", "warnings", "rationale")
        require(value.number("schemaVersion") == 1)
        require(value.getJSONArray("warnings").length() == 0)
        require(value.text("rationale") == "Reviewed catalog selection with fixed conservative training limits.")
        val days = value.getJSONArray("days")
        require(days.length() == 7)
        val parsed = (0 until days.length()).map { i ->
            val d = days.getJSONObject(i)
            d.requireKeys("date", "type", "exercises")
            val type = d.text("type")
            require(type == "workout" || type == "rest")
            val exercises = d.getJSONArray("exercises")
            require(exercises.length() == if (type == "workout") 3 else 0)
            RuntimePlanDay(date(d.text("date")), type == "workout", (0 until exercises.length()).map { j ->
                val e = exercises.getJSONObject(j)
                e.requireKeys("exerciseId", "sets", "repRange", "restSec", "cueIds", "targetRpe")
                val reps = e.getJSONArray("repRange")
                require(reps.length() == 2)
                val cues = e.getJSONArray("cueIds")
                require(cues.length() == 1)
                RuntimePlanExercise(e.text("exerciseId"), e.number("sets"),
                    integral(reps.get(0)).also { require(it == 8L) }.toInt(),
                    integral(reps.get(1)).also { require(it == 10L) }.toInt(),
                    e.number("restSec"), listOf(cues.get(0) as? String ?: error("Invalid cue ID")), e.number("targetRpe"))
            })
        }
        return RuntimeWorkoutPlan(value.text("planId"), catalogVersion, parsed)
    }

    /** Same strict wire shape for encrypted local cache; not a new server authority. */
    internal fun encodeCurrent(plan:RuntimeWorkoutPlan):JSONObject=JSONObject()
        .put("status","ready").put("catalogVersion",plan.catalogVersion)
        .put("plan",JSONObject().put("schemaVersion",1).put("planId",plan.planId)
            .put("warnings",JSONArray()).put("rationale","Reviewed catalog selection with fixed conservative training limits.")
            .put("days",JSONArray().apply{plan.days.forEach{d->
                put(JSONObject().put("date",d.date.toString()).put("type",if(d.workout)"workout" else "rest")
                    .put("exercises",JSONArray().apply{d.exercises.forEach{e->
                        put(JSONObject().put("exerciseId",e.exerciseId).put("sets",e.sets)
                            .put("repRange",JSONArray(listOf(e.minReps,e.maxReps))).put("restSec",e.restSeconds)
                            .put("cueIds",JSONArray(e.cueIds)).put("targetRpe",e.targetRpe))
                    }}))
            }}))

    fun current(value: JSONObject): CurrentRuntimePlan = when (value.text("status")) {
        "none" -> { value.requireKeys("status"); CurrentRuntimePlan.None }
        "review_required" -> { value.requireKeys("status"); CurrentRuntimePlan.ReviewRequired }
        "ready" -> {
            value.requireKeys("status", "plan", "catalogVersion")
            CurrentRuntimePlan.Ready(plan(value.getJSONObject("plan"), value.text("catalogVersion")))
        }
        else -> error("Unknown plan state")
    }

    fun generation(value: JSONObject): RuntimePlanGeneration {
        val status = value.text("status")
        val replay = value.flag("replay")
        if (status in setOf("reserved", "unknown", "released")) {
            value.requireKeys("status", "replay")
            require(replay)
            return RuntimePlanGeneration(status, replay, null)
        }
        require(status == "settled")
        if (!value.has("plan")) {
            value.requireKeys("status", "replay")
            require(replay)
            return RuntimePlanGeneration(status, replay, null)
        }
        if (value.isNull("plan")) {
            value.requireKeys("status", "replay", "plan", "trialActivated")
            require(!value.flag("trialActivated"))
            return RuntimePlanGeneration(status, replay, null)
        }
        value.requireKeys("status", "replay", "plan", "catalogVersion", "trialActivated", "trialExpiresAt")
        val activated = value.flag("trialActivated")
        val expires = if (value.isNull("trialExpiresAt")) null else integral(value.get("trialExpiresAt")).also { require(it > 0) }
        require(activated == (expires != null))
        return RuntimePlanGeneration(status, replay, plan(value.getJSONObject("plan"), value.text("catalogVersion")), activated, expires)
    }
}

/** Same authenticated HTTPS transport as profile. Caller retains the idempotency key; no automatic retry. */
class RuntimePlanClient(private val transport: RuntimeTransport) {
    suspend fun current(uid: String): CurrentRuntimePlan =
        RuntimePlanCodec.current(transport.call(uid, RuntimeRoute.PLAN_CURRENT))

    suspend fun generate(uid: String, request: RuntimePlanRequest): RuntimePlanGeneration {
        val result = RuntimePlanCodec.generation(transport.call(uid, RuntimeRoute.PLAN_GENERATE, RuntimePlanCodec.encode(request)))
        result.plan?.let { p ->
            require(p.days.first().date == request.startDate)
            require(p.days.mapIndexedNotNull { i, day -> i.takeIf { day.workout } } == request.visitOffsets.sorted())
            require(!result.trialActivated || request.trialConsent)
        }
        return result
    }
}
