package com.haebi.fitpartner.records

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.haebi.fitpartner.catalog.Difficulty
import com.haebi.fitpartner.catalog.ExerciseContext
import com.haebi.fitpartner.report.ReportPeriod
import com.haebi.fitpartner.runtime.RuntimeWorkoutFixture
import com.haebi.fitpartner.session.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDate
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class OfflineWorkoutRecoveryTest{
    @Test fun durablePlanAndPriorSessionSurvivePlanReplacementAndDoNotDuplicateSets()=runBlocking{
        val ctx=InstrumentationRegistry.getInstrumentation().targetContext
        val owner="fixture-offline-workout-"+UUID.randomUUID()
        val other="fixture-offline-workout-"+UUID.randomUUID()
        var uid=owner;var allowed=true
        fun repo(id:String)=RuntimeRecordRepository(ctx,id,{uid},{allowed})
        val r=repo(owner)
        val date=LocalDate.of(2026,12,10);val zone=RuntimeWorkoutFixture.zone
        val plan=RuntimeWorkoutFixture.plan(date);val first=RuntimeWorkoutFixture.verified(date)
        val next=VerifiedWorkoutDay.prepare(RuntimeWorkoutFixture.plan(date.plusDays(1)),date.plusDays(1),RuntimeWorkoutFixture.catalog(),
            ExerciseContext(emptySet(),Difficulty.BEGINNER,emptySet(),false))
        val clock=ClockReading(1000,"fixture-offline-first")
        try{
            val cached=CachedWorkoutPlan(1,zone,plan)
            r.cachePlan(cached)
            assertEquals(cached,repo(owner).cachedPlan())
            assertFalse(cached.matches(2,zone));assertFalse(cached.matches(1,"UTC"))
            assertFalse(r.overview(date,ReportPeriod.DAILY,date).report.hasRecords)
            var record=r.openGuidedSession(first,zone,clock)
            suspend fun act(action:SessionAction){record=r.dispatchGuidedSession(first,record,action,clock).record}
            act(SessionAction.Start(false));act(SessionAction.WarmupDone);act(SessionAction.BeginSet(false))
            act(SessionAction.FinishSet(requireNotNull(record.value.state.expectedSetId),SetResult(10,200,5)))
            assertEquals(1,record.value.state.completed.size)
            assertEquals(record,r.unfinishedSessions().single())
            assertFalse(runCatching{r.openGuidedSession(next,zone,clock)}.isSuccess)
            r.clearCachedPlan()
            assertNull(repo(owner).cachedPlan())
            assertEquals(record,repo(owner).unfinishedSessions().single())
            val recoveredDay=VerifiedWorkoutDay.recover(date,record.value.state.plan,RuntimeWorkoutFixture.catalog(),
                ExerciseContext(emptySet(),Difficulty.BEGINNER,emptySet(),false))
            assertFalse(runCatching{VerifiedWorkoutDay.recover(date,record.value.state.plan,RuntimeWorkoutFixture.catalog(false),
                ExerciseContext(emptySet(),Difficulty.BEGINNER,emptySet(),false))}.isSuccess)
            val recovered=repo(owner).openGuidedSession(recoveredDay,zone,ClockReading(2000,"fixture-offline-new"))
            assertEquals(Phase.INTERRUPTED,recovered.value.state.phase);assertEquals(record.value.state.sessionId,recovered.value.state.sessionId)
            assertEquals(1,recovered.value.state.completed.size)
            assertFalse(runCatching{r.finishInterrupted(record,clock)}.isSuccess)
            val ended=r.finishInterrupted(recovered,clock)
            assertEquals(Phase.ABORTED,ended.value.state.phase);assertTrue(r.unfinishedSessions().isEmpty())
            assertEquals(1,r.overview(date,ReportPeriod.DAILY,date).report.completedSets)
            assertEquals(Phase.IDLE,r.openGuidedSession(next,zone,clock).value.state.phase)
            uid=other;assertNull(repo(other).cachedPlan());assertTrue(repo(other).unfinishedSessions().isEmpty())
            assertFalse(runCatching{r.cachedPlan()}.isSuccess)
            uid=owner;allowed=false;assertFalse(runCatching{r.unfinishedSessions()}.isSuccess)
        }finally{allowed=true;uid=owner;r.purge();uid=other;repo(other).purge()}
        Unit
    }
}
