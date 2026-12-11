package com.haebi.fitpartner.health

import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

/** Input bounds prevent corrupt records. They are not medical targets or recommendations. */
data class DailyCheckIn(
    val date: LocalDate,
    val zone: String,
    val weightGrams: Int? = null,
    val sleepMinutes: Int? = null,
    val condition: Int? = null,
    val waterMl: Int? = null
) {
    init {
        ZoneId.of(zone)
        require(weightGrams == null || weightGrams in 20_000..500_000)
        require(sleepMinutes == null || sleepMinutes in 0..1440)
        require(condition == null || condition in 1..5)
        require(waterMl == null || waterMl in 0..20_000)
        require(listOf(weightGrams,sleepMinutes,condition,waterMl).any { it != null })
    }
}
enum class MealType { BREAKFAST, LUNCH, DINNER, SNACK }
enum class NutritionSource { USER_ENTERED, AI_ESTIMATE, USER_CORRECTED }
data class Nutrients(
    val energyKcal: Int? = null,
    val proteinDeciGrams: Int? = null,
    val carbsDeciGrams: Int? = null,
    val fatDeciGrams: Int? = null
) {
    init {
        require(energyKcal == null || energyKcal in 0..30_000)
        require(listOf(proteinDeciGrams,carbsDeciGrams,fatDeciGrams).all { it == null || it in 0..100_000 })
        require(listOf(energyKcal,proteinDeciGrams,carbsDeciGrams,fatDeciGrams).any { it != null })
    }
}
/** Broad estimate bounds for the consumed portion; the midpoint is not a measured value. */
data class NutritionRange(val lower:Nutrients,val upper:Nutrients){
    init{
        require(lower.energyKcal!=null&&upper.energyKcal!=null&&lower.energyKcal<upper.energyKcal&&upper.energyKcal<=4000)
        fun pair(a:Int?,b:Int?,max:Int)=require(a!=null&&b!=null&&a<=b&&b<=max)
        pair(lower.proteinDeciGrams,upper.proteinDeciGrams,3000)
        pair(lower.carbsDeciGrams,upper.carbsDeciGrams,5000)
        pair(lower.fatDeciGrams,upper.fatDeciGrams,2500)
    }
    fun midpoint():Nutrients{
        fun mid(a:Int?,b:Int?)=(requireNotNull(a)+requireNotNull(b)+1)/2
        return Nutrients(mid(lower.energyKcal,upper.energyKcal),mid(lower.proteinDeciGrams,upper.proteinDeciGrams),
            mid(lower.carbsDeciGrams,upper.carbsDeciGrams),mid(lower.fatDeciGrams,upper.fatDeciGrams))
    }
}
data class NutritionEntry(val original: Nutrients, val originalSource: NutritionSource, val correction: Nutrients? = null,
    val estimateRange:NutritionRange?=null) {
    init {
        require(originalSource != NutritionSource.USER_CORRECTED)
        require(estimateRange==null||(originalSource==NutritionSource.AI_ESTIMATE&&original==estimateRange.midpoint()))
    }
    val effective get() = correction ?: original
    val source get() = if(correction != null) NutritionSource.USER_CORRECTED else originalSource
}
data class MealRecord(
    val id: String,
    val date: LocalDate,
    val zone: String,
    val type: MealType,
    val foodName: String,
    val amountGrams: Int? = null,
    val nutrition: NutritionEntry? = null
) {
    init {
        require(id.matches(Regex("[a-zA-Z0-9_-]{8,80}")))
        ZoneId.of(zone)
        require(foodName.isNotBlank() && foodName.length <= 120)
        require(amountGrams == null || amountGrams in 1..30_000)
    }
    companion object {
        fun create(date: LocalDate, zone: String, type: MealType, foodName: String, amountGrams: Int? = null) =
            MealRecord(UUID.randomUUID().toString(),date,zone,type,foodName.trim(),amountGrams)
    }
}
data class Versioned<T>(val revision: Long, val value: T?)
data class MetricAverage(val average: Double?, val samples: Int)
data class CheckInSummary(
    val recordedDays: Int, val weightGrams: MetricAverage, val sleepMinutes: MetricAverage,
    val condition: MetricAverage, val waterMl: MetricAverage
)
data class MealSummary(val count: Int, val kcalTotal: Long?, val kcalSamples: Int, val estimatedMeals: Int)

object HealthSummary {
    private fun average(values: List<Int?>): MetricAverage {
        val known=values.filterNotNull()
        return MetricAverage(if(known.isEmpty())null else known.average(),known.size)
    }
    fun checkIns(records: List<DailyCheckIn>): CheckInSummary {
        require(records.map{it.date}.distinct().size==records.size)
        return CheckInSummary(records.size,average(records.map{it.weightGrams}),average(records.map{it.sleepMinutes}),
            average(records.map{it.condition}),average(records.map{it.waterMl}))
    }
    fun meals(records: List<MealRecord>): MealSummary {
        require(records.map{it.id}.distinct().size==records.size)
        val kcal=records.mapNotNull{it.nutrition?.effective?.energyKcal}
        return MealSummary(records.size,if(kcal.isEmpty())null else kcal.sumOf{it.toLong()},kcal.size,
            records.count{it.nutrition?.source==NutritionSource.AI_ESTIMATE})
    }
}
