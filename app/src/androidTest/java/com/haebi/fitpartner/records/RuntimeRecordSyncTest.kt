package com.haebi.fitpartner.records

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.haebi.fitpartner.health.*
import com.haebi.fitpartner.report.*
import com.haebi.fitpartner.runtime.RuntimeWorkoutFixture
import com.haebi.fitpartner.session.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDate
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class RuntimeRecordSyncTest{
    private val day=LocalDate.of(2026,12,11)
    private val zone="Asia/Seoul"
    private val checkKey=SyncKey("checkin",day.toString())
    private fun check(weight:Int)=SyncEntry.checked(checkKey,HealthSnapshot.encode(DailyCheckIn(day,zone,weightGrams=weight)))
    private fun remote(rev:Long,epoch:Long,bundle:SyncBundle,exists:Boolean=true)=RemoteSyncSnapshot(
        SyncMetadata(true,1,rev,epoch,exists,bundle.entries.size),bundle)
    @Test fun threeWayMergeDeletionAndServerEraseDoNotSilentlyRestore(){
        val old=SyncBundle(listOf(check(71000)))
        val base=SyncBaseline(1,0,old.markers)
        val meal=SyncEntry.checked(SyncKey("meal","fixture-meal-01"),HealthSnapshot.encode(
            MealRecord("fixture-meal-01",day,zone,MealType.LUNCH,"합성 식단",null,null)))
        val device=LocalSyncSnapshot(SyncBundle(listOf(check(72000))),base)
        val server=remote(2,0,SyncBundle(listOf(check(71000),meal)))
        val merged=previewSync(device,server)
        assertTrue(merged.conflicts.isEmpty())
        assertEquals(SyncBundle(listOf(check(72000),meal)),merged.resolve(emptyMap()))
        val conflict=previewSync(device,remote(2,0,SyncBundle(listOf(check(73000)))))
        assertEquals(1,conflict.conflicts.size)
        assertFalse(runCatching{conflict.resolve(emptyMap())}.isSuccess)
        assertEquals(SyncBundle(listOf(check(73000))),conflict.resolve(mapOf(checkKey to SyncChoice.SERVER)))
        val tombstone=SyncBundle(listOf(SyncEntry(checkKey,null)))
        assertEquals(tombstone,previewSync(LocalSyncSnapshot(SyncBundle(emptyList()),base),remote(1,0,old)).resolve(emptyMap()))
        val stale=previewSync(LocalSyncSnapshot(old,null),remote(3,0,tombstone))
        assertEquals(1,stale.conflicts.size);assertEquals(tombstone,stale.resolve(mapOf(checkKey to SyncChoice.SERVER)))
        val erased=previewSync(LocalSyncSnapshot(old,base),remote(3,1,SyncBundle(emptyList()),false))
        assertEquals(1,erased.conflicts.size);assertEquals(tombstone,erased.resolve(mapOf(checkKey to SyncChoice.SERVER)))
    }
    @Test fun localRestoreAtomicCasAndFrozenReportHistory()=runBlocking{
        val ctx=InstrumentationRegistry.getInstrumentation().targetContext
        val uid="fixture-sync-"+UUID.randomUUID()
        val other="fixture-sync-"+UUID.randomUUID()
        var current=uid;var allowed=true
        val repo=RuntimeRecordRepository(ctx,uid,{current},{allowed})
        val second=RuntimeRecordRepository(ctx,other,{current},{allowed})
        try{
            val row=repo.saveCheckIn(null,DailyCheckIn(day,zone,weightGrams=71000))
            val report=repo.overview(day,ReportPeriod.DAILY,day).report
            val saved=repo.archiveReport(report)
            assertEquals(saved,repo.archiveReport(report))
            val before=repo.localSyncSnapshot()
            val first=remote(1,0,before.bundle)
            repo.applySync(before,first.meta,first.bundle)
            assertEquals(first.bundle.markers,repo.localSyncSnapshot().baseline?.markers)
            val edited=repo.saveCheckIn(row,DailyCheckIn(day,zone,weightGrams=72000))
            assertFalse(runCatching{repo.applySync(before,first.meta,first.bundle)}.isSuccess)
            assertEquals(72000,repo.overview(day,ReportPeriod.DAILY,day).day.checkIn?.value?.weightGrams)
            assertEquals(71000.0,repo.reportHistory(report.window).single().value.metrics.weightAverage.value!!,0.0)
            val latest=repo.archiveReport(repo.overview(day,ReportPeriod.DAILY,day).report)
            assertNotEquals(saved.value.id,latest.value.id)
            assertEquals(2,repo.reportHistory(report.window).size)
            repo.remove("checkin",day.toString(),edited)
            val pending=repo.localSyncSnapshot()
            val resolved=previewSync(pending,first).resolve(emptyMap())
            assertTrue(resolved.entries.any{it.key==checkKey&&it.value==null})
            val result=remote(2,0,resolved)
            repo.applySync(pending,result.meta,result.bundle)
            assertNull(repo.overview(day,ReportPeriod.DAILY,day).day.checkIn)
            assertEquals(2,repo.reportHistory(report.window).size)
            current=other
            assertFalse(runCatching{repo.localSyncSnapshot()}.isSuccess)
            assertTrue(second.localSyncSnapshot().bundle.entries.isEmpty())
            val device2=second.localSyncSnapshot()
            val restored=previewSync(device2,result).resolve(emptyMap())
            second.applySync(device2,result.meta,restored)
            assertEquals(2,second.reportHistory(report.window).size)
            assertFalse(second.overview(day,ReportPeriod.DAILY,day).report.hasRecords)
            current=uid;allowed=false
            assertFalse(runCatching{repo.localSyncSnapshot()}.isSuccess)
        }finally{allowed=true;current=uid;repo.purge();current=other;second.purge()}
        Unit
    }
    @Test fun coverageRequiresKnownPlanWindowAndTerminalWorkoutSyncOnly()=runBlocking{
        val ctx=InstrumentationRegistry.getInstrumentation().targetContext
        val uid="fixture-sync-coverage-"+UUID.randomUUID()
        val repo=RuntimeRecordRepository(ctx,uid,{uid},{true})
        try{
            val day=LocalDate.of(2026,12,11);val dayPlan=RuntimeWorkoutFixture.verified(day)
            repo.cachePlan(CachedWorkoutPlan(1,zone,RuntimeWorkoutFixture.plan(day)))
            val initial=repo.overview(day,ReportPeriod.DAILY,day).report
            assertEquals(1,initial.planCoverage.scheduled);assertEquals(0,initial.planCoverage.completed)
            assertNull(repo.overview(day,ReportPeriod.WEEKLY,day).report.planCoverage.scheduled)
            assertTrue(repo.localSyncSnapshot().bundle.entries.isEmpty())
            val clock=ClockReading(1000,"fixture-sync-coverage")
            var row=repo.openGuidedSession(dayPlan,zone,clock)
            suspend fun act(action:SessionAction,now:ClockReading=clock){row=repo.dispatchGuidedSession(dayPlan,row,action,now).record}
            act(SessionAction.Start(false))
            assertFalse(runCatching{repo.localSyncSnapshot()}.isSuccess)
            act(SessionAction.WarmupDone)
            for(i in 0 until 6){
                act(SessionAction.BeginSet(false))
                act(SessionAction.FinishSet(requireNotNull(row.value.state.expectedSetId),SetResult(10,null,5)))
                if(row.value.state.phase==Phase.REST)act(SessionAction.RestTick,ClockReading(1000000,"fixture-sync-coverage"))
            }
            act(SessionAction.CooldownDone)
            assertEquals(Phase.COMPLETE,row.value.state.phase)
            val done=repo.overview(day,ReportPeriod.DAILY,day).report
            assertEquals(1,done.planCoverage.completed);assertEquals(100.0,done.planCoverage.percent!!,0.0)
            assertEquals(1,repo.localSyncSnapshot().bundle.entries.size)
            val archive=repo.archiveReport(done)
            assertEquals(100.0,archive.value.metrics.planCoverage.percent!!,0.0)
        }finally{repo.purge()}
        Unit
    }
}
