package com.haebi.fitpartner.health

import com.haebi.fitpartner.storage.DemoRecordDb
import com.haebi.fitpartner.storage.DemoRow
import com.haebi.fitpartner.storage.DemoRows
import java.time.LocalDate
import java.time.temporal.ChronoUnit

/** Demo-only Room implementation, all calls on IO. No actual user data or remote sync. */
class RoomHealthRecordRepository(private val db:DemoRecordDb):HealthRecordRepository {
    private fun rows(a:HealthAccess,kind:String)=DemoRows(db.rows(),a.uid,kind)
    private fun verify(a:HealthAccess){check(a.adultConfirmed&&a.healthConsent){"Health consent required"}}
    private fun <T> read(row:DemoRow?,decode:(String)->T):Versioned<T>? =
        row?.let{Versioned(it.revision,it.payload?.let(decode))}
    private fun save(rows:DemoRows,id:String,date:String,expected:Long,payload:String):Long {
        require(expected in 0 until Long.MAX_VALUE)
        val ok=if(expected==0L)rows.insert(id,1,date,payload) else rows.replace(id,expected,date,payload)
        check(ok){"Record revision conflict or deleted record"}
        return expected+1
    }
    private fun remove(rows:DemoRows,id:String,date:String,expected:Long):Long {
        check(rows.replace(id,expected,date,null)){"Record revision conflict or already deleted"}
        return expected+1
    }
    private fun range(from:LocalDate,to:LocalDate){
        require(!to.isBefore(from)&&ChronoUnit.DAYS.between(from,to)<=366)
    }
    override fun checkIn(access:HealthAccess,date:LocalDate):Versioned<DailyCheckIn>? {
        verify(access);return read(rows(access,"checkin").find(date.toString()),HealthSnapshot::checkIn)
    }
    override fun saveCheckIn(access:HealthAccess,expectedRevision:Long,value:DailyCheckIn):Versioned<DailyCheckIn>{
        verify(access);val date=value.date.toString()
        return Versioned(save(rows(access,"checkin"),date,date,expectedRevision,HealthSnapshot.encode(value)),value)
    }
    override fun deleteCheckIn(access:HealthAccess,date:LocalDate,expectedRevision:Long):Long =
        remove(rows(access,"checkin"),date.toString(),date.toString(),expectedRevision)
    override fun checkIns(access:HealthAccess,from:LocalDate,to:LocalDate):List<DailyCheckIn>{
        verify(access);range(from,to)
        return rows(access,"checkin").range(from.toString(),to.toString()).mapNotNull{it.payload?.let(HealthSnapshot::checkIn)}
    }
    override fun meal(access:HealthAccess,id:String):Versioned<MealRecord>? {
        verify(access);return read(rows(access,"meal").find(id),HealthSnapshot::meal)
    }
    override fun saveMeal(access:HealthAccess,expectedRevision:Long,value:MealRecord):Versioned<MealRecord>{
        verify(access);val r=rows(access,"meal")
        val previous=read(r.find(value.id),HealthSnapshot::meal)?.value?.nutrition
        val incoming=value.nutrition
        if(incoming?.originalSource==NutritionSource.AI_ESTIMATE&&
            (previous?.originalSource!=NutritionSource.AI_ESTIMATE||previous.original!=incoming.original))
            check(access.aiConsent){"AI consent required"}
        return Versioned(save(r,value.id,value.date.toString(),expectedRevision,HealthSnapshot.encode(value)),value)
    }
    override fun deleteMeal(access:HealthAccess,id:String,expectedRevision:Long):Long {
        val r=rows(access,"meal");val existing=requireNotNull(r.find(id))
        return remove(r,id,existing.dateKey,expectedRevision)
    }
    override fun meals(access:HealthAccess,from:LocalDate,to:LocalDate):List<MealRecord>{
        verify(access);range(from,to)
        return rows(access,"meal").range(from.toString(),to.toString()).mapNotNull{it.payload?.let(HealthSnapshot::meal)}
    }
}

