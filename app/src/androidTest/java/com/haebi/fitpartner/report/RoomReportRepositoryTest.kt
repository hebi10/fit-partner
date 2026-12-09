package com.haebi.fitpartner.report

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.haebi.fitpartner.health.*
import com.haebi.fitpartner.session.*
import com.haebi.fitpartner.storage.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDate
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class RoomReportRepositoryTest {
    @Test fun datedSessionsAndStoredHealthRecordsProduceReportWithoutInventedDates()=runBlocking {
        withContext(Dispatchers.IO){
            val ctx=InstrumentationRegistry.getInstrumentation().targetContext
            val name="fp-demo-${UUID.randomUUID()}.db"
            val date=LocalDate.of(2026,12,9)
            val db=DemoRecordDb.open(ctx,name)
            try{
                val store=RoomSessionStore(db,"fixture-workout-ui")
                var state=SessionState.create("fixture-report-session",SessionPlan("fixture-plan","fixture",listOf(PlannedExercise("fixture-a",1,30))))
                assertTrue(store.create(state,date))
                val controller=SessionController(store)
                val clock=ClockReading(0,"boot")
                fun action(a:SessionAction){state=controller.dispatch(state.sessionId,state.revision,a,clock).state}
                action(SessionAction.Start(false));action(SessionAction.WarmupDone);action(SessionAction.BeginSet(false))
                action(SessionAction.FinishSet(requireNotNull(state.expectedSetId),SetResult(10,100,4)));action(SessionAction.CooldownDone)
                val old=state.copy(sessionId="fixture-old-session",completed=emptyList(),phase=Phase.ABORTED)
                assertTrue(DemoRows(db.rows(),"fixture-workout-ui","session").insert(old.sessionId,old.revision,"",SessionSnapshot.encode(old)))
                assertEquals(date,store.datedHistory().first{it.state.sessionId==state.sessionId}.startedOn)
                val health=RoomHealthRecordRepository(db)
                val access=HealthAccess("fixture-preview",true,true)
                health.saveCheckIn(access,0,DailyCheckIn(date,"Asia/Seoul",condition=4,waterMl=0))
                health.saveMeal(access,0,MealRecord("fixture-report-meal",date,"Asia/Seoul",MealType.LUNCH,"Synthetic",nutrition=NutritionEntry(Nutrients(energyKcal=250),NutritionSource.USER_ENTERED)))
                health.saveCheckIn(HealthAccess("fixture-other",true,true),0,DailyCheckIn(date,"Asia/Seoul",weightGrams=100_000))
                val report=RoomReportRepository(db).read(ReportWindow.of(ReportPeriod.DAILY,date),date)
                assertEquals(1,report.metrics.completeSessions);assertEquals(1,report.undatedTerminalSessions)
                assertEquals(1000L,report.metrics.knownVolumeDeciKg);assertNull(report.metrics.planCoverage.percent)
                assertEquals(4.0,report.metrics.conditionAverage.value!!,0.0);assertEquals(0.0,report.metrics.waterAverage.value!!,0.0)
                assertNull(report.metrics.weightAverage.value);assertEquals(250L,report.metrics.recordedEnergyKcal)
            }finally{db.close();ctx.deleteDatabase(name)}
        }
        Unit
    }
}
