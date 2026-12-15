package com.haebi.fitpartner.records

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.haebi.fitpartner.health.*
import com.haebi.fitpartner.report.*
import com.haebi.fitpartner.session.SetResult
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDate
import java.util.UUID
import java.security.KeyStore

@RunWith(AndroidJUnit4::class)
class RuntimeRecordRepositoryTest{
    @Test fun encryptedOwnerRecordsRoundTripAndReportWithRevisionAndDeletion()=runBlocking{
        val ctx=InstrumentationRegistry.getInstrumentation().targetContext
        val a="fixture-record-"+UUID.randomUUID(); val b="fixture-record-"+UUID.randomUUID()
        var uid:String?=a;var allowed=true
        fun repo(owner:String)=RuntimeRecordRepository(ctx,owner,{uid},{allowed})
        val first=repo(a);val second=repo(b)
        val day=LocalDate.of(2026,12,10);val zone="Asia/Seoul"
        val check=DailyCheckIn(day,zone,72500,null,3,0)
        val meal=MealRecord("fixture-meal-123",day,zone,MealType.LUNCH,"SYNTHETIC_FOOD_ONLY",100, NutritionEntry(Nutrients(250),NutritionSource.USER_ENTERED))
        val workout=ManualWorkout("fixture-workout-123",day,zone,"SYNTHETIC_WORKOUT_ONLY",2,listOf(SetResult(10,200,null),SetResult(8,null,6)),WorkoutOutcome.COMPLETE)
        try{
            val checkVersion=first.saveCheckIn(null,check)
            val mealVersion=first.saveMeal(null,meal)
            first.saveWorkout(null,workout)
            val opened=repo(a).overview(day,ReportPeriod.WEEKLY,day)
            assertEquals(check,opened.day.checkIn?.value)
            assertEquals(meal,opened.day.meals.single().value)
            assertEquals(workout,opened.day.workouts.single().value)
            assertEquals(1,opened.report.workoutSessions);assertEquals(2,opened.report.completedSets)
            assertEquals(2000L,opened.report.knownVolumeDeciKg)
            assertNull(opened.report.planCoverage.scheduled);assertNull(opened.report.sleepAverage.value)
            assertEquals(0.0,opened.report.waterAverage.value!!,0.0)
            assertEquals(250L,opened.report.recordedEnergyKcal)
            withContext(Dispatchers.IO){
                val db=RuntimeRecordDb.open(ctx)
                try{
                    val rows=db.rows().all(accountHash(a));assertEquals(3,rows.size)
                    assertTrue(rows.all{row->row.encrypted[0]==1.toByte()&&!row.encrypted.toString(Charsets.UTF_8).contains("SYNTHETIC")})
                    val row=rows.first()
                    assertTrue(runCatching{RecordCipher(accountHash(a)).decrypt(row.copy(revision=row.revision+1))}.isFailure)
                    assertTrue(runCatching{RecordCipher(accountHash(b)).decrypt(row)}.isFailure)
                }finally{db.close()}
            }
            val edit=first.saveCheckIn(checkVersion,check.copy(weightGrams=72000))
            assertTrue(runCatching{first.saveCheckIn(checkVersion,check)}.exceptionOrNull() is RecordConflict)
            first.remove("checkin",day.toString(),edit)
            val replacement=first.saveCheckIn(null,check)
            assertNotEquals(edit.slot,replacement.slot)
            assertTrue(runCatching{first.saveCheckIn(checkVersion,check)}.exceptionOrNull() is RecordConflict)
            uid=b
            assertFalse(runCatching{first.overview(day,ReportPeriod.DAILY,day)}.isSuccess)
            assertFalse(second.overview(day,ReportPeriod.DAILY,day).report.hasRecords)
            second.saveCheckIn(null,check.copy(weightGrams=70000))
            uid=a;allowed=false
            assertFalse(runCatching{first.saveMeal(null,meal.copy(id="fixture-meal-456"))}.isSuccess)
            assertFalse(runCatching{first.overview(day,ReportPeriod.DAILY,day)}.isSuccess)
            first.remove("meal",meal.id,mealVersion)
            first.purge()
            allowed=true;assertFalse(first.overview(day,ReportPeriod.DAILY,day).report.hasRecords)
            uid=b;assertEquals(70000,second.overview(day,ReportPeriod.DAILY,day).day.checkIn?.value?.weightGrams)
        }finally{
            allowed=true;uid=a;first.purge();uid=b;second.purge()
        }
        Unit
    }

    @Test fun deviceExportIsOwnerScopedAndContainsOnlyUserRecords()=runBlocking{
        val ctx=InstrumentationRegistry.getInstrumentation().targetContext
        val a="fixture-export-"+UUID.randomUUID();val b="fixture-export-"+UUID.randomUUID()
        var uid:String?=a;var allowed=true
        val first=RuntimeRecordRepository(ctx,a,{uid},{allowed})
        val second=RuntimeRecordRepository(ctx,b,{uid},{allowed})
        val day=LocalDate.of(2026,12,10)
        try{
            first.saveCheckIn(null,DailyCheckIn(day,"Asia/Seoul",weightGrams=71000))
            uid=b;second.saveCheckIn(null,DailyCheckIn(day,"Asia/Seoul",weightGrams=73000))
            assertTrue(runCatching{first.exportDeviceRecords()}.isFailure)
            uid=a
            val bytes=first.exportDeviceRecords()
            val json=org.json.JSONObject(bytes.toString(Charsets.UTF_8))
            bytes.fill(0)
            assertEquals("device-records",json.getString("scope"))
            assertEquals(1,json.getInt("schema"))
            val records=json.getJSONArray("records")
            assertEquals(1,records.length())
            val item=records.getJSONObject(0)
            assertEquals("checkin",item.getString("kind"))
            assertEquals(71000,item.getJSONObject("value").getInt("weight"))
            assertFalse(json.toString().contains("73000"))
            assertFalse(json.toString().contains(a))
            assertFalse(json.toString().contains(accountHash(a)))
            allowed=false;assertTrue(runCatching{first.exportDeviceRecords()}.isFailure)
            allowed=true;assertEquals(1,org.json.JSONObject(first.exportDeviceRecords().toString(Charsets.UTF_8)).getJSONArray("records").length())
        }finally{allowed=true;uid=a;first.purge();uid=b;second.purge()}
        Unit
    }

    @Test fun lostKeyAndTamperedCiphertextFailClosedButPurgeStillWorks()=runBlocking{
        val ctx=InstrumentationRegistry.getInstrumentation().targetContext
        val owner="fixture-tamper-"+UUID.randomUUID()
        val hash=accountHash(owner)
        val repo=RuntimeRecordRepository(ctx,owner,{owner},{true})
        val day=LocalDate.of(2026,12,10)
        try{
            repo.saveCheckIn(null,DailyCheckIn(day,"Asia/Seoul",sleepMinutes=450))
            withContext(Dispatchers.IO){
                val db=RuntimeRecordDb.open(ctx)
                try{
                    val row=db.rows().all(hash).single()
                    val bytes=row.encrypted.copyOf()
                    bytes[bytes.lastIndex]=(bytes.last().toInt() xor 1).toByte()
                    assertEquals(1,db.rows().replace(hash,row.slot,row.revision,row.revision,bytes))
                }finally{db.close()}
            }
            assertFalse(runCatching{repo.overview(day,ReportPeriod.DAILY,day)}.isSuccess)
            repo.purge()
            repo.saveCheckIn(null,DailyCheckIn(day,"Asia/Seoul",sleepMinutes=0))
            withContext(Dispatchers.IO){
                KeyStore.getInstance("AndroidKeyStore").apply{load(null);deleteEntry("fp-private-records-v1-"+hash)}
            }
            assertFalse(runCatching{repo.overview(day,ReportPeriod.DAILY,day)}.isSuccess)
            assertFalse(runCatching{repo.saveMeal(null,MealRecord.create(day,"Asia/Seoul",MealType.LUNCH,"SYNTHETIC"))}.isSuccess)
            repo.purge()
            assertFalse(repo.overview(day,ReportPeriod.DAILY,day).report.hasRecords)
        }finally{repo.purge()}
        Unit
    }
}
