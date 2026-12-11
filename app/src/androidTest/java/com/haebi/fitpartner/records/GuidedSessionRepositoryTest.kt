package com.haebi.fitpartner.records

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.haebi.fitpartner.report.ReportPeriod
import com.haebi.fitpartner.runtime.RuntimeWorkoutFixture
import com.haebi.fitpartner.session.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDate
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class GuidedSessionRepositoryTest{
    @Test fun persistedSetsRecoverWithoutDuplicationAndRemainAccountScoped()=runBlocking{
        val ctx=InstrumentationRegistry.getInstrumentation().targetContext
        val owner="fixture-guided-"+UUID.randomUUID()
        val other="fixture-guided-"+UUID.randomUUID()
        var uid=owner
        var consent=true
        fun repo(id:String)=RuntimeRecordRepository(ctx,id,{uid},{consent})
        val first=repo(owner)
        val date=LocalDate.of(2026,12,10)
        val zone=RuntimeWorkoutFixture.zone
        val plan=RuntimeWorkoutFixture.verified(date)
        val clock=ClockReading(1000,"fixture-controller-one")
        try{
            var record=first.openGuidedSession(plan,zone,clock)
            assertEquals(Phase.IDLE,record.value.state.phase)
            assertFalse(first.overview(date,ReportPeriod.DAILY,date).report.hasRecords)
            suspend fun act(action:SessionAction){
                record=first.dispatchGuidedSession(plan,record,action,clock).record
            }
            act(SessionAction.Start(false));act(SessionAction.WarmupDone);act(SessionAction.BeginSet(false))
            val before=record
            val id=requireNotNull(record.value.state.expectedSetId)
            act(SessionAction.FinishSet(id,SetResult(10,200,5)))
            assertEquals(Phase.REST,record.value.state.phase)
            assertEquals(1,record.value.state.completed.size)
            assertFalse(runCatching{first.dispatchGuidedSession(plan,before,SessionAction.FinishSet(id,SetResult(10,200,5)),clock)}.isSuccess)
            val report=first.overview(date,ReportPeriod.DAILY,date)
            assertEquals(1,report.report.workoutSessions);assertEquals(1,report.report.completedSets)
            assertEquals(2000L,report.report.knownVolumeDeciKg)
            assertTrue(report.day.workouts.isEmpty())
            withContext(Dispatchers.IO){
                val db=RuntimeRecordDb.open(ctx)
                try{
                    val row=db.rows().all(accountHash(owner)).single()
                    assertFalse(row.encrypted.toString(Charsets.UTF_8).contains("fixture-runtime-plan"))
                    assertFalse(runCatching{RecordCipher(accountHash(other)).decrypt(row)}.isSuccess)
                }finally{db.close()}
            }
            val recovered=repo(owner).openGuidedSession(plan,zone,ClockReading(2000,"fixture-controller-two"))
            assertEquals(record.value.state.sessionId,recovered.value.state.sessionId)
            assertEquals(Phase.INTERRUPTED,recovered.value.state.phase)
            assertEquals(1,recovered.value.state.completed.size)
            val stopped=first.dispatchGuidedSession(plan,recovered,SessionAction.SafetyStop,ClockReading(2000,"fixture-controller-two"))
            assertEquals(Phase.SAFETY_STOP,stopped.record.value.state.phase)
            assertEquals(1,first.overview(date,ReportPeriod.DAILY,date).report.stoppedSessions)
            assertEquals(stopped.record,first.openGuidedSession(plan,zone,clock))
            uid=other
            assertFalse(runCatching{first.openGuidedSession(plan,zone,clock)}.isSuccess)
            assertFalse(repo(other).overview(date,ReportPeriod.DAILY,date).report.hasRecords)
            uid=owner;consent=false
            assertFalse(runCatching{first.openGuidedSession(plan,zone,clock)}.isSuccess)
            first.remove("session",plan.sessionPlan.id,stopped.record.version)
            consent=true
            assertFalse(first.overview(date,ReportPeriod.DAILY,date).report.hasRecords)
        }finally{consent=true;uid=owner;first.purge();uid=other;repo(other).purge()}
        Unit
    }
}
