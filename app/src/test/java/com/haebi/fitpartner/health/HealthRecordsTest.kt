package com.haebi.fitpartner.health

import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate

class HealthRecordsTest {
    private val date=LocalDate.of(2026,12,9)
    private val alice=HealthAccess("fixture-alice",true,true)
    private val bob=HealthAccess("fixture-bob",true,true)
    private val entry=DailyCheckIn(date,"Asia/Seoul",weightGrams=70_000,waterMl=0)
    private val meal=MealRecord("fixture-meal",date,"Asia/Seoul",MealType.LUNCH,"Synthetic meal",100)

    @Test fun absentValuesAreDistinctFromZero(){
        val result=HealthSummary.checkIns(listOf(entry))
        assertEquals(1,result.recordedDays);assertEquals(0.0,result.waterMl.average!!,0.0)
        assertEquals(1,result.waterMl.samples);assertNull(result.sleepMinutes.average)
        assertEquals(0,result.sleepMinutes.samples)
        assertEquals(70_000.0,result.weightGrams.average!!,0.0)
    }
    @Test fun onlyRecordedSamplesContributeToAverages(){
        val result=HealthSummary.checkIns(listOf(entry,DailyCheckIn(date.plusDays(1),"Asia/Seoul",waterMl=1000)))
        assertEquals(2,result.recordedDays)
        assertEquals(500.0,result.waterMl.average!!,0.0)
        assertEquals(1,result.weightGrams.samples)
    }
    @Test fun invalidDatesZonesAndInputBoundsRejected(){
        assertTrue(runCatching{entry.copy(zone="Not/AZone")}.isFailure)
        assertTrue(runCatching{entry.copy(weightGrams=-1)}.isFailure)
        assertTrue(runCatching{entry.copy(sleepMinutes=1441)}.isFailure)
        assertTrue(runCatching{DailyCheckIn(date,"Asia/Seoul")}.isFailure)
        assertTrue(runCatching{meal.copy(foodName=" ")}.isFailure)
        assertTrue(runCatching{Nutrients(energyKcal=-1)}.isFailure)
    }
    @Test fun usersCannotReadOrModifyOtherOwnersRecords(){
        val r=InMemoryHealthRecordRepository()
        assertEquals(1L,r.saveCheckIn(alice,0,entry).revision)
        assertNull(r.checkIn(bob,date));assertTrue(r.checkIns(bob,date,date).isEmpty())
        assertTrue(runCatching{r.saveCheckIn(bob,1,entry)}.isFailure)
        r.saveMeal(alice,0,meal);assertNull(r.meal(bob,meal.id))
        assertTrue(runCatching{r.deleteMeal(bob,meal.id,1)}.isFailure)
    }
    @Test fun consentRevocationBlocksSensitiveAccess(){
        val r=InMemoryHealthRecordRepository()
        r.saveCheckIn(alice,0,entry)
        for(a in listOf(alice.copy(healthConsent=false),alice.copy(adultConfirmed=false))){
            assertTrue(runCatching{r.checkIn(a,date)}.isFailure)
            assertTrue(runCatching{r.saveMeal(a,0,meal)}.isFailure)
        }
    }
    @Test fun staleRevisionAndDeletedRecordsCannotBeSilentlyRestored(){
        val r=InMemoryHealthRecordRepository()
        r.saveCheckIn(alice,0,entry)
        assertTrue(runCatching{r.saveCheckIn(alice,0,entry)}.isFailure)
        assertEquals(2L,r.saveCheckIn(alice,1,entry.copy(waterMl=200)).revision)
        assertEquals(3L,r.deleteCheckIn(alice,date,2))
        assertNull(r.checkIn(alice,date)?.value)
        assertTrue(r.checkIns(alice,date,date).isEmpty())
        assertTrue(runCatching{r.saveCheckIn(alice,3,entry)}.isFailure)
    }
    @Test fun originalAiEstimatePreservedAndCorrectionsClearlyLabeled(){
        val r=InMemoryHealthRecordRepository()
        val estimate=NutritionEntry(Nutrients(energyKcal=400),NutritionSource.AI_ESTIMATE)
        val estimated=meal.copy(nutrition=estimate)
        assertTrue(runCatching{r.saveMeal(alice,0,estimated)}.isFailure)
        r.saveMeal(alice.copy(aiConsent=true),0,estimated)
        val corrected=estimated.copy(nutrition=estimate.copy(correction=Nutrients(energyKcal=350)))
        r.saveMeal(alice,1,corrected)
        assertEquals(400,r.meal(alice,meal.id)?.value?.nutrition?.original?.energyKcal)
        assertEquals(350,r.meal(alice,meal.id)?.value?.nutrition?.effective?.energyKcal)
        assertEquals(NutritionSource.USER_CORRECTED,r.meal(alice,meal.id)?.value?.nutrition?.source)
    }
    @Test fun summaryDistinguishesPartialMealsAndMissingNutrition(){
        val result=HealthSummary.meals(listOf(meal,meal.copy(id="fixture-meal2",nutrition=NutritionEntry(Nutrients(energyKcal=0),NutritionSource.USER_ENTERED))))
        assertEquals(2,result.count);assertEquals(1,result.kcalSamples);assertEquals(0L,result.kcalTotal)
        assertNull(HealthSummary.meals(listOf(meal)).kcalTotal)
    }
    @Test fun pastDatesRemainStableAcrossTimezoneChanges(){
        val r=InMemoryHealthRecordRepository()
        r.saveCheckIn(alice,0,entry)
        r.saveCheckIn(alice,0,entry.copy(date=date.plusDays(1),zone="America/Los_Angeles"))
        assertEquals(listOf(date,date.plusDays(1)),r.checkIns(alice,date,date.plusDays(1)).map{it.date})
        assertEquals("Asia/Seoul",r.checkIn(alice,date)?.value?.zone)
    }
    @Test fun authenticatedOwnerCanDeleteAfterConsentWithdrawal(){
        val r=InMemoryHealthRecordRepository()
        r.saveCheckIn(alice,0,entry)
        r.saveMeal(alice,0,meal)
        val withdrawn=alice.copy(healthConsent=false,aiConsent=false)
        assertTrue(runCatching{r.checkIn(withdrawn,date)}.isFailure)
        assertTrue(runCatching{r.deleteCheckIn(bob.copy(healthConsent=false),date,1)}.isFailure)
        assertEquals(2L,r.deleteCheckIn(withdrawn,date,1))
        assertEquals(2L,r.deleteMeal(withdrawn,meal.id,1))
        assertNull(r.checkIn(alice,date)?.value)
        assertNull(r.meal(alice,meal.id)?.value)
    }
    @Test fun mealDeleteUsesRevisionAndHidesFromSummaries(){
        val r=InMemoryHealthRecordRepository();r.saveMeal(alice,0,meal)
        assertTrue(runCatching{r.deleteMeal(alice,meal.id,0)}.isFailure)
        assertEquals(2L,r.deleteMeal(alice,meal.id,1))
        assertTrue(r.meals(alice,date,date).isEmpty())
        assertTrue(runCatching{r.saveMeal(alice,2,meal)}.isFailure)
    }
}
