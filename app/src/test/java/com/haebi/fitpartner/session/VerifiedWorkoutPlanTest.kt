package com.haebi.fitpartner.session

import com.haebi.fitpartner.catalog.*
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate

class VerifiedWorkoutPlanTest {
    private val start = LocalDate.of(2026, 12, 30)
    private val context = ExerciseContext(setOf("dumbbell"), Difficulty.BEGINNER, emptySet(), false)
    private fun catalog(ready: Boolean = true) = ExerciseCatalog(
        1, "fixture-catalog", ready, setOf("shoulder", "knee"), setOf("fixture"),
        (0 until 50).map { i ->
            ExerciseRecord("fixture-$i", "테스트 종목 $i", listOf("fixture $i"),
                when (i) { 0 -> "horizontal_push"; 1 -> "horizontal_pull"; 2 -> "hinge"; else -> "squat" },
                setOf("fixture"), if (i == 0) setOf("dumbbell") else emptySet(), Difficulty.BEGINNER,
                listOf("검수 합성 안내 $i"), "합성 호흡", listOf("합성 주의"), setOf("shoulder"),
                emptyList(), setOf("fixture"), if (ready) "approved" else "pending",
                if (ready) "2026-12-10" else null, if (ready) "SYNTHETIC TEST ONLY" else null)
        })
    private fun exercise(i: Int) = RuntimePlanExercise("fixture-$i", 2, 8, 10, 90, listOf("fixture-$i:cue:1"), 5)
    private fun plan() = RuntimeWorkoutPlan("fixture-plan-one", "fixture-catalog", (0L..6L).map { offset ->
        val workout = offset in setOf(0L, 2L, 4L)
        RuntimePlanDay(start.plusDays(offset), workout, if (workout) listOf(exercise(0), exercise(1), exercise(2)) else emptyList())
    })

    @Test fun reviewedPlanMapsToSessionAndOnlyReviewedCatalogSpeech() {
        val verified = VerifiedWorkoutDay.prepare(plan(), start, catalog(), context)
        assertEquals(listOf("fixture-0", "fixture-1", "fixture-2"), verified.sessionPlan.exercises.map { it.id })
        assertEquals(90, verified.sessionPlan.exercises.first().restSeconds)
        val initial = SessionState.create("fixture-session-01", verified.sessionPlan)
        val now = ClockReading(0, "fixture-boot")
        val warmup = SessionEngine.reduce(initial, SessionAction.Start(false), initial.revision, now)
        val intro = SessionEngine.reduce(warmup.state, SessionAction.WarmupDone, warmup.state.revision, now)
        val spoken = verified.message(requireNotNull(intro.cue), intro.state)
        assertTrue(spoken.contains("테스트 종목 0"))
        assertTrue(spoken.contains("검수 합성 안내 0"))
        val begun = SessionEngine.reduce(intro.state, SessionAction.BeginSet(false), intro.state.revision, now)
        assertTrue(verified.message(requireNotNull(begun.cue), begun.state).contains("8회에서 10회"))
        val stopped = SessionEngine.reduce(begun.state, SessionAction.SafetyStop, -1, now)
        assertEquals(Phase.SAFETY_STOP, stopped.state.phase)
        assertTrue(verified.message(requireNotNull(stopped.cue), stopped.state).contains("운동을 중단하세요"))
    }

    @Test fun pendingCatalogVersionEquipmentRestrictionsSymptomsAndRestDayFailClosed() {
        for (ctx in listOf(context.copy(availableEquipment = emptySet()), context.copy(restrictions = setOf("shoulder")),
            context.copy(activeSymptoms = true), context.copy(activeSymptoms = null))) {
            assertFalse(runCatching { VerifiedWorkoutDay.prepare(plan(), start, catalog(), ctx) }.isSuccess)
        }
        assertFalse(runCatching { VerifiedWorkoutDay.prepare(plan(), start, catalog(false), context) }.isSuccess)
        assertFalse(runCatching { VerifiedWorkoutDay.prepare(plan().copy(catalogVersion = "old"), start, catalog(), context) }.isSuccess)
        assertFalse(runCatching { VerifiedWorkoutDay.prepare(plan(), start.plusDays(1), catalog(), context) }.isSuccess)
    }

    @Test fun unsupportedDoseWrongGroupAndDateAreRejected() {
        assertFalse(runCatching { exercise(0).copy(sets = 4) }.isSuccess)
        assertFalse(runCatching { exercise(0).copy(cueIds = listOf("other:cue:1")) }.isSuccess)
        val p = plan()
        val wrong = p.copy(days = p.days.mapIndexed { index, day ->
            if (index == 0) day.copy(exercises = day.exercises.reversed()) else day
        })
        assertFalse(runCatching { VerifiedWorkoutDay.prepare(wrong, start, catalog(), context) }.isSuccess)
        assertFalse(runCatching { p.copy(days = p.days.dropLast(1)) }.isSuccess)
    }
}
