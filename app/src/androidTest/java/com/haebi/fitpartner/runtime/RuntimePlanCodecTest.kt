package com.haebi.fitpartner.runtime

import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDate

@RunWith(AndroidJUnit4::class)
class RuntimePlanCodecTest {
    private val start = LocalDate.of(2026, 12, 10)
    private fun plan(): JSONObject {
        val days = JSONArray()
        for (i in 0..6) {
            val workout = i in listOf(0, 2, 4)
            val exercises = JSONArray()
            if (workout) for (id in listOf("fixture-push", "fixture-pull", "fixture-lower")) {
                exercises.put(JSONObject().put("exerciseId", id).put("sets", 2)
                    .put("repRange", JSONArray(listOf(8, 10))).put("restSec", 90)
                    .put("cueIds", JSONArray(listOf(id + ":cue:1"))).put("targetRpe", 5))
            }
            days.put(JSONObject().put("date", start.plusDays(i.toLong()).toString())
                .put("type", if (workout) "workout" else "rest").put("exercises", exercises))
        }
        return JSONObject().put("schemaVersion", 1).put("planId", "fixture-plan-one")
            .put("days", days).put("warnings", JSONArray())
            .put("rationale", "Reviewed catalog selection with fixed conservative training limits.")
    }

    private fun ready(value: JSONObject = plan()) = JSONObject().put("status", "ready")
        .put("catalogVersion", "fixture-catalog").put("plan", value)

    @Test fun strictPlanCodecRejectsArbitraryModelTextUnknownFieldsAndInvalidLimits() {
        val p = (RuntimePlanCodec.current(ready()) as CurrentRuntimePlan.Ready).plan
        assertEquals(7, p.days.size); assertEquals(3, p.days.count { it.workout })
        assertEquals(CurrentRuntimePlan.None, RuntimePlanCodec.current(JSONObject().put("status", "none")))
        assertEquals(CurrentRuntimePlan.ReviewRequired, RuntimePlanCodec.current(JSONObject().put("status", "review_required")))
        assertFalse(runCatching { RuntimePlanCodec.current(ready(plan().put("rationale", "unreviewed"))) }.isSuccess)
        assertFalse(runCatching { RuntimePlanCodec.current(ready(plan().put("rawText", "unreviewed"))) }.isSuccess)
        val bad = plan()
        bad.getJSONArray("days").getJSONObject(0).getJSONArray("exercises").getJSONObject(0).put("sets", 3)
        assertFalse(runCatching { RuntimePlanCodec.current(ready(bad)) }.isSuccess)
    }

    @Test fun authenticatedClientPreservesKeyAndVerifiesResponseSchedule() = runBlocking {
        var calls = 0
        val request = RuntimePlanRequest("fixture-plan-request-01", 1, start, listOf(4, 0, 2), false, true)
        val transport = object : RuntimeTransport {
            override suspend fun call(uid: String, route: RuntimeRoute, body: JSONObject?): JSONObject {
                calls++
                assertEquals("fixture-user", uid)
                assertEquals(RuntimeRoute.PLAN_GENERATE, route)
                assertEquals(request.requestKey, body!!.getString("requestKey"))
                assertEquals(0, body.getJSONArray("visitOffsets").getInt(0))
                assertFalse(body.has("uid")); assertFalse(body.has("profile")); assertFalse(body.has("price"))
                return JSONObject().put("status", "settled").put("replay", false).put("plan", plan())
                    .put("catalogVersion", "fixture-catalog").put("trialActivated", true).put("trialExpiresAt", 1_800_000_000_000L)
            }
        }
        val client = RuntimePlanClient(transport)
        assertTrue(client.generate("fixture-user", request).trialActivated)
        assertFalse(runCatching { client.generate("fixture-user", request.copy(visitOffsets = listOf(1, 2, 4))) }.isSuccess)
        assertEquals(2, calls)
        assertFalse(runCatching { request.copy(activeSymptoms = true) }.isSuccess)
        val pending = RuntimePlanCodec.generation(JSONObject().put("status", "unknown").put("replay", true))
        assertNull(pending.plan); assertEquals("unknown", pending.status)
        Unit
    }
}
