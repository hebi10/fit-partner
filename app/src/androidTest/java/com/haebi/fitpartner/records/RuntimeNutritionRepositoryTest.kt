package com.haebi.fitpartner.records

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.haebi.fitpartner.health.*
import com.haebi.fitpartner.report.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDate
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class RuntimeNutritionRepositoryTest{
    @Test fun confirmedEstimateCorrectionAndReportSelectionStayEncryptedAndScoped()=runBlocking{
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val owner="fixture-estimate-"+UUID.randomUUID()
        val other="fixture-estimate-"+UUID.randomUUID()
        var uid=owner
        fun repo(id:String)=RuntimeRecordRepository(context,id,{uid},{true})
        val r=repo(owner)
        val date=LocalDate.of(2026,12,10)
        val range=NutritionRange(Nutrients(180,300,0,30),Nutrients(260,400,50,100))
        val entry=NutritionEntry(range.midpoint(),NutritionSource.AI_ESTIMATE,estimateRange=range)
        val meal=MealRecord.create(date,"Asia/Seoul",MealType.LUNCH,"합성 식단",150).copy(nutrition=entry)
        try{
            assertFalse(runCatching{r.saveMeal(null,meal)}.isSuccess)
            // Photo-based estimates may have no measured portion; preserve the estimate range and no fabricated grams.
            val photoMeal=MealRecord.create(date,"Asia/Seoul",MealType.LUNCH,"합성 사진 식단",null).copy(nutrition=entry)
            val photoVersion=r.saveConfirmedPhotoEstimate(photoMeal)
            assertFalse(runCatching{r.saveConfirmedPhotoEstimate(photoMeal)}.isSuccess)
            assertNull(r.overview(date,ReportPeriod.WEEKLY,date).day.meals.single().value.amountGrams)
            assertEquals(entry,r.overview(date,ReportPeriod.WEEKLY,date).day.meals.single().value.nutrition)
            r.remove("meal",photoMeal.id,photoVersion)
            val v=r.saveConfirmedEstimate(meal)
            assertFalse(runCatching{r.saveConfirmedEstimate(meal)}.isSuccess)
            val loaded=r.overview(date,ReportPeriod.WEEKLY,date)
            assertEquals(entry,loaded.day.meals.single().value.nutrition)
            assertEquals(220L,loaded.report.recordedEnergyKcal)
            assertEquals(1,loaded.report.estimatedMealCount)
            val value=SavedReportSelection(reportPeriodKey(loaded.report),localFactFingerprint(loaded.report),listOf("nutrition"))
            val savedVersion=r.saveReportSelection(null,value)
            assertEquals(value,repo(owner).reportSelection(value.periodKey)?.value)
            val corrected=meal.copy(nutrition=entry.copy(correction=Nutrients(200,350,20,70)))
            assertFalse(runCatching{r.saveMeal(v,corrected.copy(amountGrams=151))}.isSuccess)
            r.saveMeal(v,corrected)
            val changed=r.overview(date,ReportPeriod.WEEKLY,date)
            assertEquals(range,changed.day.meals.single().value.nutrition?.estimateRange)
            assertEquals(NutritionSource.USER_CORRECTED,changed.day.meals.single().value.nutrition?.source)
            assertEquals(200L,changed.report.recordedEnergyKcal)
            assertFalse(value.matches(changed.report))
            uid=other
            assertNull(repo(other).reportSelection(value.periodKey))
            assertFalse(runCatching{r.reportSelection(value.periodKey)}.isSuccess)
            uid=owner;r.remove("report-selection",value.periodKey,savedVersion)
            assertNull(r.reportSelection(value.periodKey))
        }finally{uid=owner;r.purge();uid=other;repo(other).purge()}
        Unit
    }
}
