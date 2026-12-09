package com.haebi.fitpartner.report

import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Test

class ReportMetricsTest{
    private val day=LocalDate.of(2026,12,9)
    private val week=ReportWindow.of(ReportPeriod.WEEKLY,day)
    private fun metrics(plans:List<PlannedDay>?=null,workouts:List<WorkoutFact> = emptyList(),checkIns:List<CheckInFact> = emptyList(),meals:List<MealFact> = emptyList(),asOf:LocalDate=day)=
        ReportAggregator.calculate(week,asOf,plans,workouts,checkIns,meals)
    @Test fun calendarWindowsRespectMonthAndYear(){
        assertEquals(LocalDate.of(2026,12,7),week.start)
        assertEquals(LocalDate.of(2027,1,3),ReportWindow.of(ReportPeriod.WEEKLY,LocalDate.of(2027,1,1)).end)
        assertEquals(LocalDate.of(2028,2,29),ReportWindow.of(ReportPeriod.MONTHLY,LocalDate.of(2028,2,5)).end)
    }
    @Test fun noDataIsNotZero(){
        val m=metrics()
        assertFalse(m.hasRecords);assertNull(m.planCoverage.percent);assertNull(m.weightAverage.value)
        assertNull(m.weightChangeGrams);assertNull(m.recordedEnergyKcal);assertNull(m.knownVolumeDeciKg)
        assertNull(metrics(plans=emptyList()).planCoverage.percent)
    }
    @Test fun onlyElapsedScheduledDaysCountAndDuplicateSessionsDoNotDoubleCount(){
        val plans=listOf(PlannedDay("p1",day),PlannedDay("p2",day.plusDays(2)))
        val m=metrics(plans,listOf(WorkoutFact("s1",day,"p1",3,3,WorkoutOutcome.COMPLETE,200),
            WorkoutFact("s2",day,"p1",3,3,WorkoutOutcome.COMPLETE,300),
            WorkoutFact("s3",day.plusDays(2),"p2",3,3,WorkoutOutcome.COMPLETE,300)))
        assertEquals(2,m.workoutSessions);assertEquals(1,m.planCoverage.completed)
        assertEquals(1,m.planCoverage.scheduled);assertEquals(100.0,m.planCoverage.percent!!,0.0)
        assertEquals(500L,m.knownVolumeDeciKg);assertEquals(1,m.workoutDays)
    }
    @Test fun partialAndSafetyStopsAreNotFullCompletion(){
        val m=metrics(listOf(PlannedDay("p1",day)),listOf(WorkoutFact("s1",day,"p1",3,1,WorkoutOutcome.PARTIAL),
            WorkoutFact("s2",day,"p1",3,2,WorkoutOutcome.SAFETY_STOP)))
        assertEquals(0,m.completeSessions);assertEquals(1,m.partialSessions);assertEquals(1,m.stoppedSessions)
        assertEquals(0.0,m.planCoverage.percent!!,0.0);assertEquals(3,m.completedSets)
    }
    @Test fun changesUseChronologicalKnownValuesAndZeroRemainsKnown(){
        val m=metrics(checkIns=listOf(CheckInFact(day,weightGrams=70000,waterMl=0),CheckInFact(day.minusDays(1),weightGrams=71000),
            CheckInFact(day.minusDays(2),sleepMinutes=420)))
        assertEquals(-1000,m.weightChangeGrams);assertEquals(2,m.weightAverage.samples);assertEquals(70500.0,m.weightAverage.value!!,0.0)
        assertEquals(0.0,m.waterAverage.value!!,0.0);assertEquals(1,m.sleepAverage.samples)
        assertNull(metrics(checkIns=listOf(CheckInFact(day,weightGrams=70000))).weightChangeGrams)
    }
    @Test fun recordedNutritionIsPartialAndEstimateFlagPreserved(){
        val m=metrics(meals=listOf(MealFact("m1",day,500,true),MealFact("m2",day,null,false),MealFact("m3",day,0,false)))
        assertEquals(3,m.mealCount);assertEquals(2,m.energySamples);assertEquals(500L,m.recordedEnergyKcal);assertEquals(1,m.estimatedMealCount)
    }
    @Test fun duplicatesAndInvalidCompletionRejected(){
        val w=WorkoutFact("same",day,null,3,1,WorkoutOutcome.PARTIAL)
        assertTrue(runCatching{metrics(workouts=listOf(w,w))}.isFailure)
        assertTrue(runCatching{WorkoutFact("bad",day,null,3,1,WorkoutOutcome.COMPLETE)}.isFailure)
    }
    @Test fun reportVersionsIdempotentAndOwnerScoped(){
        val store=ReportVersions();val m=metrics()
        assertEquals(1L,store.save("fixture-a","revision-1",m).version)
        assertEquals(1L,store.save("fixture-a","revision-1",m).version)
        val later=metrics(checkIns=listOf(CheckInFact(day,waterMl=100)))
        assertTrue(runCatching{store.save("fixture-a","revision-1",later)}.isFailure)
        assertEquals(2L,store.save("fixture-a","revision-2",later).version)
        assertEquals(2,store.history("fixture-a",week,day).size)
        assertTrue(store.history("fixture-b",week,day).isEmpty())
    }
}
