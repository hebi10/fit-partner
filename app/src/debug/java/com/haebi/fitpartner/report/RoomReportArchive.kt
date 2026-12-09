package com.haebi.fitpartner.report

import android.content.Context
import com.haebi.fitpartner.storage.DemoRecordDb
import com.haebi.fitpartner.storage.DemoRows
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.time.LocalDate
import java.util.concurrent.Callable

internal data class ArchivedReport(val id:String,val version:Long,val window:ReportWindow,val asOf:LocalDate,
    val savedAt:Long,val factsJson:String,val explanation:List<String>)

/** Immutable saved snapshots for the demo owner. No auto-save, no network, no production health data. */
internal class RoomReportArchive(private val db:DemoRecordDb,owner:String="fixture-report-preview"){
    private val rows=DemoRows(db.rows(),owner,"report")
    private fun digest(value:String)=MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8)).joinToString(""){"%02x".format(it.toInt() and 255)}
    private fun key(window:ReportWindow,asOf:LocalDate)="${window.period.name}:${window.start}:${asOf}:"
    private fun sample(s:SampleAverage)=JSONObject().put("value",s.value?:JSONObject.NULL).put("samples",s.samples)
    private fun facts(r:ReportReadback):String{
        val m=r.metrics
        return JSONObject().put("schema",1).put("period",m.window.period.name).put("start",m.window.start.toString())
            .put("end",m.window.end.toString()).put("asOf",m.asOf.toString())
            .put("workoutSessions",m.workoutSessions).put("completeSessions",m.completeSessions).put("partialSessions",m.partialSessions)
            .put("stoppedSessions",m.stoppedSessions).put("workoutDays",m.workoutDays)
            .put("covered",m.planCoverage.completed).put("scheduled",m.planCoverage.scheduled?:JSONObject.NULL)
            .put("completedSets",m.completedSets).put("volumeDeciKg",m.knownVolumeDeciKg?:JSONObject.NULL).put("volumeSamples",m.volumeSamples)
            .put("checkInDays",m.checkInDays).put("weight",sample(m.weightAverage)).put("weightChangeGrams",m.weightChangeGrams?:JSONObject.NULL)
            .put("sleep",sample(m.sleepAverage)).put("water",sample(m.waterAverage)).put("condition",sample(m.conditionAverage))
            .put("mealCount",m.mealCount).put("energyKcal",m.recordedEnergyKcal?:JSONObject.NULL).put("energySamples",m.energySamples)
            .put("estimatedMeals",m.estimatedMealCount).put("undatedTerminalSessions",r.undatedTerminalSessions)
            .put("incompleteSessions",r.incompleteSessions).toString()
    }
    private fun decode(id:String,payload:String):ArchivedReport{
        val j=JSONObject(payload);check(j.getInt("schema")==1)
        val raw=j.getString("facts")
        check(digest(raw)==j.getString("digest"))
        val f=JSONObject(raw)
        val window=ReportWindow(ReportPeriod.valueOf(f.getString("period")),LocalDate.parse(f.getString("start")),LocalDate.parse(f.getString("end")))
        val asOf=LocalDate.parse(f.getString("asOf"))
        check(asOf in window.start..window.end)
        val notes=j.getJSONArray("explanation")
        val version=j.getLong("version")
        check(version>=1&&id==key(window,asOf)+version)
        return ArchivedReport(id,version,window,asOf,j.getLong("savedAt"),raw,(0 until notes.length()).map{notes.getString(it)})
    }
    fun save(window:ReportWindow,asOf:LocalDate):ArchivedReport=db.runInTransaction(Callable{
        val report=RoomReportRepository(db).read(window,asOf)
        check(report.metrics.hasRecords){"No recorded facts"}
        val m=report.metrics
        val raw=facts(report);val fingerprint=digest(raw)
        val prefix=key(window,m.asOf)
        val existing=rows.all().filter{it.recordId.startsWith(prefix)}
        existing.mapNotNull{row->row.payload?.let{decode(row.recordId,it)}}.firstOrNull{digest(it.factsJson)==fingerprint}?.let{return@Callable it}
        check(existing.size<100&&rows.all().size<1000){"Archive capacity reached"}
        val version=(existing.maxOfOrNull{it.recordId.removePrefix(prefix).toLong()}?:0L)+1
        val id=prefix+version
        val payload=JSONObject().put("schema",1).put("version",version).put("savedAt",System.currentTimeMillis())
            .put("digest",fingerprint).put("facts",raw).put("explanation",JSONArray(ReportExplanation.local(m))).toString()
        check(rows.insert(id,1,window.start.toString(),payload))
        decode(id,payload)
    })
    fun history(window:ReportWindow):List<ArchivedReport> = rows.range(window.start.toString(),window.start.toString())
        .mapNotNull{r->r.payload?.let{decode(r.recordId,it)}}.filter{it.window==window}
        .sortedWith(compareByDescending<ArchivedReport>{it.asOf}.thenByDescending{it.version})
    fun delete(id:String):Boolean=db.runInTransaction(Callable{
        val row=rows.find(id)?:return@Callable false
        if(row.payload==null)return@Callable false
        rows.replace(id,row.revision,row.dateKey,null)
    })
    companion object{
        suspend fun <T> use(context:Context,dbName:String,block:(RoomReportArchive)->T):T=withContext(Dispatchers.IO){
            val db=DemoRecordDb.open(context,dbName)
            try{block(RoomReportArchive(db))}finally{db.close()}
        }
    }
}
