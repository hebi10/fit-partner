package com.haebi.fitpartner.records
import com.haebi.fitpartner.report.WorkoutOutcome
import com.haebi.fitpartner.session.SetResult
import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Test
class ManualWorkoutTest{
    private val day=LocalDate.of(2026,12,10)
    @Test fun onlyActuallyEnteredSetsAreCounted(){
        val w=ManualWorkout("fixture-workout",day,"Asia/Seoul","Synthetic",3,listOf(SetResult(5,100,null),SetResult(8,null,null)),WorkoutOutcome.PARTIAL)
        val f=w.fact()
        assertEquals(3,f.plannedSets);assertEquals(2,f.completedSets);assertEquals(500L,f.knownVolumeDeciKg)
        assertNull(f.plannedDayId)
        assertTrue(runCatching{w.copy(outcome=WorkoutOutcome.COMPLETE)}.isFailure)
        assertTrue(runCatching{w.copy(sets=emptyList())}.isFailure)
        assertEquals(0,w.copy(sets=emptyList(),outcome=WorkoutOutcome.SAFETY_STOP).fact().completedSets)
    }
}
