package com.haebi.fitpartner.health

import java.time.LocalDate

/** Auth adapter provides UID and consent. A client record must never carry its own owner. */
data class HealthAccess(val uid: String, val adultConfirmed: Boolean, val healthConsent: Boolean, val aiConsent: Boolean = false) {
    init { require(uid.isNotBlank() && uid.length<=128) }
}
interface HealthRecordRepository {
    fun checkIn(access: HealthAccess, date: LocalDate): Versioned<DailyCheckIn>?
    fun saveCheckIn(access: HealthAccess, expectedRevision: Long, value: DailyCheckIn): Versioned<DailyCheckIn>
    fun deleteCheckIn(access: HealthAccess,date: LocalDate,expectedRevision: Long): Long
    fun checkIns(access: HealthAccess,from: LocalDate,to: LocalDate): List<DailyCheckIn>
    fun meal(access: HealthAccess,id: String): Versioned<MealRecord>?
    fun saveMeal(access: HealthAccess,expectedRevision: Long,value: MealRecord): Versioned<MealRecord>
    fun deleteMeal(access: HealthAccess,id: String,expectedRevision: Long): Long
    fun meals(access: HealthAccess,from: LocalDate,to: LocalDate): List<MealRecord>
}

/** In-memory development adapter only. Room persistence, auth integration and secure deletion follow. */
class InMemoryHealthRecordRepository : HealthRecordRepository {
    private data class Key(val uid: String,val id: String)
    private val checks=mutableMapOf<Key,Versioned<DailyCheckIn>>()
    private val mealRows=mutableMapOf<Key,Versioned<MealRecord>>()
    private fun verify(a: HealthAccess) {
        check(a.adultConfirmed && a.healthConsent){"Health record access requires adult confirmation and consent"}
    }
    private fun nextRevision(current:Long?,expected:Long):Long {
        require(expected>=0)
        check((current?:0L)==expected){"Record revision conflict"}
        check(expected<Long.MAX_VALUE)
        return expected+1
    }
    private fun range(from:LocalDate,to:LocalDate) {
        require(!to.isBefore(from))
        require(java.time.temporal.ChronoUnit.DAYS.between(from,to)<=366)
    }
    @Synchronized override fun checkIn(access:HealthAccess,date:LocalDate):Versioned<DailyCheckIn>? {
        verify(access);return checks[Key(access.uid,date.toString())]
    }
    @Synchronized override fun saveCheckIn(access:HealthAccess,expectedRevision:Long,value:DailyCheckIn):Versioned<DailyCheckIn>{
        verify(access);val key=Key(access.uid,value.date.toString())
        val existing=checks[key]
        check(existing==null||existing.value!=null){"Deleted record cannot be silently restored"}
        return Versioned(nextRevision(existing?.revision,expectedRevision),value).also{checks[key]=it}
    }
    @Synchronized override fun deleteCheckIn(access:HealthAccess,date:LocalDate,expectedRevision:Long):Long{
        // Verified owner may delete their data even after health consent withdrawal.
        val key=Key(access.uid,date.toString());val old=requireNotNull(checks[key])
        check(old.value!=null){"Already deleted"}
        return nextRevision(old.revision,expectedRevision).also{checks[key]=Versioned(it,null)}
    }
    @Synchronized override fun checkIns(access:HealthAccess,from:LocalDate,to:LocalDate):List<DailyCheckIn>{
        verify(access);range(from,to)
        return checks.filterKeys{it.uid==access.uid}.values.mapNotNull{it.value}.filter{it.date in from..to}.sortedBy{it.date}
    }
    @Synchronized override fun meal(access:HealthAccess,id:String):Versioned<MealRecord>?{
        verify(access);return mealRows[Key(access.uid,id)]
    }
    @Synchronized override fun saveMeal(access:HealthAccess,expectedRevision:Long,value:MealRecord):Versioned<MealRecord>{
        verify(access);val key=Key(access.uid,value.id);val existing=mealRows[key]
        check(existing==null||existing.value!=null){"Deleted record cannot be silently restored"}
        val previous=existing?.value?.nutrition
        val incoming=value.nutrition
        // New AI estimates require consent; retained estimates can still be read or manually corrected.
        if(incoming?.originalSource==NutritionSource.AI_ESTIMATE && (previous?.originalSource!=NutritionSource.AI_ESTIMATE || previous.original!=incoming.original))
            check(access.aiConsent){"AI consent required for a new estimate"}
        return Versioned(nextRevision(existing?.revision,expectedRevision),value).also{mealRows[key]=it}
    }
    @Synchronized override fun deleteMeal(access:HealthAccess,id:String,expectedRevision:Long):Long{
        // Deletion remains available independently of recording/AI consent.
        val key=Key(access.uid,id);val old=requireNotNull(mealRows[key])
        check(old.value!=null){"Already deleted"}
        return nextRevision(old.revision,expectedRevision).also{mealRows[key]=Versioned(it,null)}
    }
    @Synchronized override fun meals(access:HealthAccess,from:LocalDate,to:LocalDate):List<MealRecord>{
        verify(access);range(from,to)
        return mealRows.filterKeys{it.uid==access.uid}.values.mapNotNull{it.value}.filter{it.date in from..to}.sortedWith(compareBy({it.date},{it.id}))
    }
}
