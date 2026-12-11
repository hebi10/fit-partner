package com.haebi.fitpartner.records

import com.haebi.fitpartner.report.*
import org.json.JSONObject
import java.time.LocalDate
import java.security.MessageDigest

internal fun recordDigest(value:String)=MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
    .joinToString(""){"%02x".format(it.toInt() and 255)}

/** Immutable locally calculated numeric snapshot. AI cannot supply or rewrite the values. */
internal data class ArchivedRuntimeReport(val metrics:ReportMetrics){
    init{
        val m=metrics
        require(m.hasRecords&&m.asOf in m.window.start..m.window.end)
        require(m.workoutSessions in 0..5000&&m.checkInDays in 0..31&&m.mealCount in 0..5000)
        require(listOf(m.completeSessions,m.partialSessions,m.stoppedSessions,m.workoutDays,m.volumeSamples).all{it in 0..m.workoutSessions})
        require(m.completeSessions+m.partialSessions+m.stoppedSessions==m.workoutSessions&&m.workoutDays<=31)
        require(m.completedSets in 0..160000&&m.volumeSamples<=m.workoutSessions)
        require(m.knownVolumeDeciKg==null||m.knownVolumeDeciKg in 0..500_000_000_000L)
        require((m.knownVolumeDeciKg==null)==(m.volumeSamples==0))
        require(m.planCoverage.scheduled==null||m.planCoverage.scheduled in 0..31)
        require(m.planCoverage.scheduled!=null||m.planCoverage.completed==0)
        require(m.planCoverage.completed<=m.completeSessions)
        require(m.energySamples in 0..m.mealCount&&m.estimatedMealCount in 0..m.energySamples)
        require((m.recordedEnergyKcal==null)==(m.energySamples==0))
        require(m.recordedEnergyKcal==null||m.recordedEnergyKcal in 0..150_000_000L)
        require(m.weightChangeGrams==null||m.weightChangeGrams in -480000..480000)
        fun sample(a:SampleAverage,min:Double,max:Double){
            require(a.samples in 0..m.checkInDays&&(a.value==null)==(a.samples==0))
            require(a.value==null||a.value.isFinite()&&a.value in min..max)
        }
        sample(m.weightAverage,20000.0,500000.0);sample(m.sleepAverage,0.0,1440.0)
        sample(m.waterAverage,0.0,20000.0);sample(m.conditionAverage,1.0,5.0)
    }
    private fun sample(s:SampleAverage)=JSONObject().put("value",s.value?:JSONObject.NULL).put("samples",s.samples)
    fun encode():String{
        val m=metrics
        return JSONObject().put("schema",1).put("metrics",JSONObject()
            .put("period",m.window.period.name).put("start",m.window.start.toString()).put("end",m.window.end.toString())
            .put("asOf",m.asOf.toString()).put("workoutSessions",m.workoutSessions).put("completeSessions",m.completeSessions)
            .put("partialSessions",m.partialSessions).put("stoppedSessions",m.stoppedSessions).put("workoutDays",m.workoutDays)
            .put("covered",m.planCoverage.completed).put("scheduled",m.planCoverage.scheduled?:JSONObject.NULL)
            .put("completedSets",m.completedSets).put("volumeDeciKg",m.knownVolumeDeciKg?:JSONObject.NULL).put("volumeSamples",m.volumeSamples)
            .put("checkInDays",m.checkInDays).put("weight",sample(m.weightAverage)).put("weightChangeGrams",m.weightChangeGrams?:JSONObject.NULL)
            .put("sleep",sample(m.sleepAverage)).put("water",sample(m.waterAverage)).put("condition",sample(m.conditionAverage))
            .put("mealCount",m.mealCount).put("energyKcal",m.recordedEnergyKcal?:JSONObject.NULL).put("energySamples",m.energySamples)
            .put("estimatedMeals",m.estimatedMealCount)).toString()
    }
    val id get()=recordDigest(encode())
    override fun toString()="ArchivedRuntimeReport(redacted)"
    companion object{
        private fun JSONObject.long(k:String):Long=when(val v=get(k)){is Int->v.toLong();is Long->v;else->error("Invalid number")}
        private fun JSONObject.int(k:String)=long(k).also{require(it in Int.MIN_VALUE.toLong()..Int.MAX_VALUE.toLong())}.toInt()
        private fun JSONObject.maybeInt(k:String)=if(isNull(k))null else int(k)
        private fun JSONObject.maybeLong(k:String)=if(isNull(k))null else long(k)
        private fun JSONObject.sample(k:String):SampleAverage{
            val j=getJSONObject(k);require(j.keys().asSequence().toSet()==setOf("value","samples"))
            return SampleAverage(if(j.isNull("value"))null else (j.get("value") as? Number?:error("Invalid average")).toDouble(),j.int("samples"))
        }
        fun decode(raw:String):ArchivedRuntimeReport{
            val j=JSONObject(raw)
            require(j.keys().asSequence().toSet()==setOf("schema","metrics")&&j.int("schema")==1)
            val f=j.getJSONObject("metrics")
            require(f.keys().asSequence().toSet()==setOf("period","start","end","asOf","workoutSessions","completeSessions","partialSessions",
                "stoppedSessions","workoutDays","covered","scheduled","completedSets","volumeDeciKg","volumeSamples","checkInDays","weight",
                "weightChangeGrams","sleep","water","condition","mealCount","energyKcal","energySamples","estimatedMeals"))
            val window=ReportWindow(ReportPeriod.valueOf(f.getString("period")),LocalDate.parse(f.getString("start")),LocalDate.parse(f.getString("end")))
            return ArchivedRuntimeReport(ReportMetrics(window,LocalDate.parse(f.getString("asOf")),f.int("workoutSessions"),
                f.int("completeSessions"),f.int("partialSessions"),f.int("stoppedSessions"),f.int("workoutDays"),
                Coverage(f.int("covered"),f.maybeInt("scheduled")),f.int("completedSets"),f.maybeLong("volumeDeciKg"),f.int("volumeSamples"),
                f.int("checkInDays"),f.sample("weight"),f.maybeInt("weightChangeGrams"),f.sample("sleep"),f.sample("water"),
                f.int("mealCount"),f.maybeLong("energyKcal"),f.int("energySamples"),f.int("estimatedMeals"),f.sample("condition")))
        }
    }
}
