package com.haebi.fitpartner.report

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.haebi.fitpartner.storage.DemoRecordDb
import com.haebi.fitpartner.health.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDate
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class RoomReportArchiveTest{
    @Test fun archivePersistsPriorVersionsAndDoesNotSilentlyRestoreDeletedReport()=runBlocking{
        withContext(Dispatchers.IO){
            val ctx=InstrumentationRegistry.getInstrumentation().targetContext
            val name="fp-demo-${UUID.randomUUID()}.db"
            val date=LocalDate.of(2026,12,9);val window=ReportWindow.of(ReportPeriod.DAILY,date)
            val access=HealthAccess("fixture-preview",true,true)
            try{
                var db=DemoRecordDb.open(ctx,name)
                val first:ArchivedReport
                try{
                    val archive=RoomReportArchive(db)
                    assertTrue(runCatching{archive.save(window,date)}.isFailure)
                    val health=RoomHealthRecordRepository(db)
                    val c=DailyCheckIn(date,"Asia/Seoul",waterMl=0)
                    health.saveCheckIn(access,0,c)
                    first=archive.save(window,date)
                    assertEquals(1L,first.version);assertEquals(first.id,archive.save(window,date).id)
                    health.saveCheckIn(access,1,c.copy(waterMl=500))
                    val next=archive.save(window,date)
                    assertEquals(2L,next.version);assertNotEquals(first.factsJson,next.factsJson)
                    assertTrue(RoomReportArchive(db,"fixture-other").history(window).isEmpty())
                }finally{db.close()}
                db=DemoRecordDb.open(ctx,name)
                try{
                    val archive=RoomReportArchive(db)
                    assertEquals(listOf(2L,1L),archive.history(window).map{it.version})
                    assertEquals(first.factsJson,archive.history(window).last().factsJson)
                    assertTrue(archive.delete(first.id))
                    assertFalse(archive.delete(first.id))
                    assertEquals(listOf(2L),archive.history(window).map{it.version})
                }finally{db.close()}
            }finally{ctx.deleteDatabase(name)}
        }
        Unit
    }
}
