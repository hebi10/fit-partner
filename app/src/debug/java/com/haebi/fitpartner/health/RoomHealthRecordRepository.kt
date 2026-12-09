package com.haebi.fitpartner.health

import com.haebi.fitpartner.storage.DemoRecordDb
import com.haebi.fitpartner.storage.DemoRow
import com.haebi.fitpartner.storage.DemoRows
import org.json.JSONObject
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

internal object HealthSnapshot{
    private fun n(value:Any?)=value?:JSONObject.NULL
    private fun JSONObject.intOrNull(key:String)=if(isNull(key))null else getInt(key)
    private fun nutrients(v:Nutrients)=JSONObject().put("kcal",n(v.energyKcal)).put("protein",n(v.proteinDeciGrams))
        .put("carbs",n(v.carbsDeciGrams)).put("fat",n(v.fatDeciGrams))
    private fun parseNutrients(j:JSONObject)=Nutrients(j.intOrNull("kcal"),j.intOrNull("protein"),j.intOrNull("carbs"),j.intOrNull("fat"))
    fun encode(v:DailyCheckIn)=JSONObject().put("schema",1).put("date",v.date.toString()).put("zone",v.zone)
        .put("weight",n(v.weightGrams)).put("sleep",n(v.sleepMinutes)).put("condition",n(v.condition)).put("water",n(v.waterMl)).toString()
    fun checkIn(raw:String):DailyCheckIn{
        val j=JSONObject(raw);require(j.getInt("schema")==1)
        return DailyCheckIn(LocalDate.parse(j.getString("date")),j.getString("zone"),j.intOrNull("weight"),j.intOrNull("sleep"),j.intOrNull("condition"),j.intOrNull("water"))
    }
    fun encode(v:MealRecord)=JSONObject().put("schema",1).put("id",v.id).put("date",v.date.toString()).put("zone",v.zone)
        .put("type",v.type.name).put("name",v.foodName).put("amount",n(v.amountGrams)).put("nutrition",n(v.nutrition?.let{
            JSONObject().put("original",nutrients(it.original)).put("source",it.originalSource.name).put("correction",n(it.correction?.let(::nutrients)))
        })).toString()
    fun meal(raw:String):MealRecord{
        val j=JSONObject(raw);require(j.getInt("schema")==1)
        val nutrition=if(j.isNull("nutrition"))null else j.getJSONObject("nutrition").let{
            NutritionEntry(parseNutrients(it.getJSONObject("original")),NutritionSource.valueOf(it.getString("source")),
                if(it.isNull("correction"))null else parseNutrients(it.getJSONObject("correction")))
        }
        return MealRecord(j.getString("id"),LocalDate.parse(j.getString("date")),j.getString("zone"),
            MealType.valueOf(j.getString("type")),j.getString("name"),j.intOrNull("amount"),nutrition)
    }
}
