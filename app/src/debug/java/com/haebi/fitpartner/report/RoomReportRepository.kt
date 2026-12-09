package com.haebi.fitpartner.report

import android.content.Context
import com.haebi.fitpartner.health.HealthAccess
import com.haebi.fitpartner.health.RoomHealthRecordRepository
import com.haebi.fitpartner.health.NutritionSource
import com.haebi.fitpartner.session.Phase
import com.haebi.fitpartner.session.RoomSessionStore
import com.haebi.fitpartner.storage.DemoRecordDb
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.util.concurrent.Callable

internal data class ReportReadback(val metrics:ReportMetrics,val undatedTerminalSessions:Int,val incompleteSessions:Int)
internal class RoomReportRepository(private val db:DemoRecordDb,
    private val workoutOwner:String="fixture-workout-ui",
    private val healthOwner:String="fixture-preview"){
    /** Single DB read transaction; explicit fixture namespaces only, no real owner inference. */
    fun read(window:ReportWindow,asOf:LocalDate):ReportReadback = db.runInTransaction(Callable {
        require(!asOf.isBefore(window.start))
        val through=minOf(window.end,asOf)
        val sessions=RoomSessionStore(db,workoutOwner).datedHistory()
        val health=RoomHealthRecordRepository(db)
        val access=HealthAccess(healthOwner,true,true,false)
        val workouts=sessions.mapNotNull { row ->
            val date=row.startedOn?:return@mapNotNull null
            if(date !in window.start..through || !row.state.terminal)return@mapNotNull null
            val s=row.state
            val planned=s.plan.exercises.sumOf{it.sets}
            val outcome=when(s.phase){
                Phase.SAFETY_STOP->WorkoutOutcome.SAFETY_STOP
                Phase.ABORTED->WorkoutOutcome.ABORTED
                Phase.COMPLETE->if(s.completed.size==planned)WorkoutOutcome.COMPLETE else WorkoutOutcome.PARTIAL
                else->return@mapNotNull null
            }
            val known=s.completed.mapNotNull{ c->c.result.weightDeciKg?.let{it.toLong()*c.result.reps}}
            WorkoutFact(s.sessionId,date,null,planned,s.completed.size,outcome,known.takeIf{it.isNotEmpty()}?.sum())
        }
        val checks=health.checkIns(access,window.start,through).map{CheckInFact(it.date,it.weightGrams,it.sleepMinutes,it.waterMl,it.condition)}
        val meals=health.meals(access,window.start,through).map{MealFact(it.id,it.date,it.nutrition?.effective?.energyKcal,it.nutrition?.source==NutritionSource.AI_ESTIMATE)}
        // No durable verified schedule in this fixture DB. A denominator of zero would be misleading.
        ReportReadback(ReportAggregator.calculate(window,through,null,workouts,checks,meals),
            sessions.count{it.state.terminal&&it.startedOn==null},
            sessions.count{!it.state.terminal&&it.startedOn?.let{d->d in window.start..through}==true})
    })
    companion object {
        suspend fun load(context:Context,window:ReportWindow,asOf:LocalDate,dbName:String="fp-demo-records-v1.db"):ReportReadback =
            withContext(Dispatchers.IO){
                val db=DemoRecordDb.open(context,dbName)
                try{RoomReportRepository(db).read(window,asOf)}finally{db.close()}
            }
    }
}
