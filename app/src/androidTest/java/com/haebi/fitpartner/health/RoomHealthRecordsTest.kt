package com.haebi.fitpartner.health

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.haebi.fitpartner.storage.DemoRecordDb
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDate
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class RoomHealthRecordsTest {
    @Test fun reopenPreservesOptionalFieldsAndOwnerDeletion()=runBlocking {
        withContext(Dispatchers.IO){
            val ctx=InstrumentationRegistry.getInstrumentation().targetContext
            val name="fp-demo-${UUID.randomUUID()}.db"
            val date=LocalDate.of(2026,12,9)
            val owner=HealthAccess("fixture-alice",true,true,true)
            val other=HealthAccess("fixture-bob",true,true)
            val meal=MealRecord("fixture-meal",date,"Asia/Seoul",MealType.LUNCH,"Synthetic",100,
                NutritionEntry(Nutrients(energyKcal=400),NutritionSource.AI_ESTIMATE))
            try{
                var db=DemoRecordDb.open(ctx,name)
                try{
                    val r=RoomHealthRecordRepository(db)
                    val check=DailyCheckIn(date,"Asia/Seoul",weightGrams=70_000,waterMl=0)
                    assertEquals(1L,r.saveCheckIn(owner,0,check).revision)
                    assertNull(r.checkIn(other,date))
                    assertTrue(runCatching{r.saveCheckIn(owner,0,check)}.isFailure)
                    r.saveMeal(owner,0,meal)
                    r.saveMeal(owner.copy(aiConsent=false),1,meal.copy(nutrition=meal.nutrition!!.copy(correction=Nutrients(energyKcal=350))))
                }finally{db.close()}
                db=DemoRecordDb.open(ctx,name)
                try{
                    val r=RoomHealthRecordRepository(db)
                    val check=requireNotNull(r.checkIn(owner,date)?.value)
                    assertNull(check.sleepMinutes);assertEquals(0,check.waterMl)
                    assertEquals(350,r.meal(owner,meal.id)?.value?.nutrition?.effective?.energyKcal)
                    val revoked=owner.copy(healthConsent=false,aiConsent=false)
                    assertTrue(runCatching{r.checkIn(revoked,date)}.isFailure)
                    assertTrue(runCatching{r.deleteMeal(other,meal.id,2)}.isFailure)
                    assertEquals(2L,r.deleteCheckIn(revoked,date,1))
                    assertEquals(3L,r.deleteMeal(revoked,meal.id,2))
                    assertTrue(r.meals(owner,date,date).isEmpty())
                    assertNull(r.checkIn(owner,date)?.value)
                    assertTrue(runCatching{r.saveCheckIn(owner,2,check)}.isFailure)
                }finally{db.close()}
            }finally{ctx.deleteDatabase(name)}
        }
        Unit
    }
}
