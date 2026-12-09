package com.haebi.fitpartner.report

import java.time.LocalDate
import java.time.YearMonth
import java.time.DayOfWeek
import java.time.temporal.ChronoUnit
import java.time.temporal.TemporalAdjusters

enum class ReportPeriod { DAILY, WEEKLY, MONTHLY }
data class ReportWindow(val period:ReportPeriod,val start:LocalDate,val end:LocalDate){
    init{
        require(!end.isBefore(start))
        require(ChronoUnit.DAYS.between(start,end)<=30)
        when(period){
            ReportPeriod.DAILY->require(start==end)
            ReportPeriod.WEEKLY->require(start.dayOfWeek==DayOfWeek.MONDAY&&end==start.plusDays(6))
            ReportPeriod.MONTHLY->require(start.dayOfMonth==1&&end==YearMonth.from(start).atEndOfMonth())
        }
    }
    companion object{
        fun of(period:ReportPeriod,day:LocalDate):ReportWindow=when(period){
            ReportPeriod.DAILY->ReportWindow(period,day,day)
            ReportPeriod.WEEKLY->day.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)).let{ReportWindow(period,it,it.plusDays(6))}
            ReportPeriod.MONTHLY->YearMonth.from(day).let{ReportWindow(period,it.atDay(1),it.atEndOfMonth())}
        }
    }
}

data class PlannedDay(val id:String,val date:LocalDate){
    init{require(id.isNotBlank()&&id.length<=100)}
}
enum class WorkoutOutcome{COMPLETE,PARTIAL,ABORTED,SAFETY_STOP}
data class WorkoutFact(val id:String,val date:LocalDate,val plannedDayId:String?,val plannedSets:Int,
    val completedSets:Int,val outcome:WorkoutOutcome,val knownVolumeDeciKg:Long?=null){
    init{
        require(id.isNotBlank()&&id.length<=100)
        require(plannedSets in 1..32&&completedSets in 0..plannedSets)
        require(outcome!=WorkoutOutcome.COMPLETE||completedSets==plannedSets)
        require(knownVolumeDeciKg==null||knownVolumeDeciKg in 0..100_000_000L)
        require(completedSets!=0||knownVolumeDeciKg==null||knownVolumeDeciKg==0L)
    }
}
data class CheckInFact(val date:LocalDate,val weightGrams:Int?=null,val sleepMinutes:Int?=null,val waterMl:Int?=null,val condition:Int?=null){
    init{
        require(weightGrams==null||weightGrams in 20_000..500_000)
        require(sleepMinutes==null||sleepMinutes in 0..1440)
        require(waterMl==null||waterMl in 0..20_000)
        require(condition==null||condition in 1..5)
        require(listOf(weightGrams,sleepMinutes,waterMl,condition).any{it!=null})
    }
}
data class MealFact(val id:String,val date:LocalDate,val energyKcal:Int?,val estimated:Boolean){
    init{require(id.isNotBlank()&&id.length<=100);require(energyKcal==null||energyKcal in 0..30_000)}
}
data class SampleAverage(val value:Double?,val samples:Int)
data class Coverage(val completed:Int,val scheduled:Int?){
    init{require(completed>=0&&(scheduled==null||completed<=scheduled))}
    val percent:Double? get()=scheduled?.takeIf{it>0}?.let{completed*100.0/it}
}
data class ReportMetrics(
    val window:ReportWindow,val asOf:LocalDate,val workoutSessions:Int,val completeSessions:Int,
    val partialSessions:Int,val stoppedSessions:Int,val workoutDays:Int,val planCoverage:Coverage,
    val completedSets:Int,val knownVolumeDeciKg:Long?,val volumeSamples:Int,
    val checkInDays:Int,val weightAverage:SampleAverage,val weightChangeGrams:Int?,
    val sleepAverage:SampleAverage,val waterAverage:SampleAverage,
    val mealCount:Int,val recordedEnergyKcal:Long?,val energySamples:Int,val estimatedMealCount:Int,
    val conditionAverage:SampleAverage=SampleAverage(null,0)
){
    val hasRecords get()=workoutSessions>0||checkInDays>0||mealCount>0
}

object ReportAggregator{
    private fun avg(input:List<Int?>):SampleAverage{
        val known=input.filterNotNull()
        return SampleAverage(known.takeIf{it.isNotEmpty()}?.average(),known.size)
    }
    /** Pass null plans when schedule coverage is unknown; an empty list is a known rest period.
     * Input from a trusted same-owner record repository, not external AI output.
     */
    fun calculate(window:ReportWindow,asOf:LocalDate,plans:List<PlannedDay>?,workouts:List<WorkoutFact>,
        checkIns:List<CheckInFact>,meals:List<MealFact>):ReportMetrics{
        require(!asOf.isBefore(window.start))
        val end=minOf(asOf,window.end)
        fun includes(d:LocalDate)=d in window.start..end
        require(workouts.map{it.id}.distinct().size==workouts.size)
        require(checkIns.map{it.date}.distinct().size==checkIns.size)
        require(meals.map{it.id}.distinct().size==meals.size)
        require(plans==null||plans.map{it.id}.distinct().size==plans.size)
        require(plans==null||plans.map{it.date}.distinct().size==plans.size)
        val eligiblePlans=plans?.filter{includes(it.date)}?.associateBy{it.id}
        val w=workouts.filter{includes(it.date)}
        val c=checkIns.filter{includes(it.date)}.sortedBy{it.date}
        val m=meals.filter{includes(it.date)}
        val covered=if(eligiblePlans==null)0 else w.filter{
            it.outcome==WorkoutOutcome.COMPLETE&&it.plannedDayId!=null&&eligiblePlans[it.plannedDayId]?.date==it.date
        }.mapNotNull{it.plannedDayId}.distinct().size
        val volumes=w.mapNotNull{it.knownVolumeDeciKg}
        val weights=c.mapNotNull{it.weightGrams}
        val energy=m.mapNotNull{it.energyKcal}
        return ReportMetrics(window,end,w.size,w.count{it.outcome==WorkoutOutcome.COMPLETE},
            w.count{it.outcome==WorkoutOutcome.PARTIAL},w.count{it.outcome in setOf(WorkoutOutcome.SAFETY_STOP,WorkoutOutcome.ABORTED)},
            w.filter{it.completedSets>0}.map{it.date}.distinct().size,Coverage(covered,eligiblePlans?.size),
            w.sumOf{it.completedSets},volumes.takeIf{it.isNotEmpty()}?.sum(),volumes.size,
            c.size,avg(c.map{it.weightGrams}),if(weights.size>=2)weights.last()-weights.first() else null,
            avg(c.map{it.sleepMinutes}),avg(c.map{it.waterMl}),
            m.size,energy.takeIf{it.isNotEmpty()}?.sumOf{it.toLong()},energy.size,m.count{it.estimated&&it.energyKcal!=null},avg(c.map{it.condition}))
    }
}

data class ReportSnapshot(val period:ReportWindow,val asOf:LocalDate,val version:Long,val inputRevision:String,val metrics:ReportMetrics)
class ReportVersions {
    private val versions=mutableMapOf<Triple<String,ReportWindow,LocalDate>,MutableList<ReportSnapshot>>()
    /** In-memory reference, scoped by verified owner; no AI narration or production persistence. */
    @Synchronized fun save(owner:String,inputRevision:String,metrics:ReportMetrics):ReportSnapshot{
        require(owner.isNotBlank()&&owner.length<=128&&inputRevision.isNotBlank()&&inputRevision.length<=128)
        val list=versions.getOrPut(Triple(owner,metrics.window,metrics.asOf)){mutableListOf()}
        list.firstOrNull{it.inputRevision==inputRevision}?.let{
            check(it.metrics==metrics){"Revision reused with different data"}
            return it
        }
        return ReportSnapshot(metrics.window,metrics.asOf,list.size.toLong()+1,inputRevision,metrics).also{list.add(it)}
    }
    @Synchronized fun history(owner:String,window:ReportWindow,asOf:LocalDate):List<ReportSnapshot> =
        versions[Triple(owner,window,minOf(asOf,window.end))]?.toList().orEmpty()
}
