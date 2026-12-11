package com.haebi.fitpartner.records

import com.haebi.fitpartner.report.ReportExplanation
import com.haebi.fitpartner.report.ReportMetrics
import com.haebi.fitpartner.report.ReportPeriod
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.time.temporal.WeekFields
import java.util.Locale

internal fun reportPeriodKey(m:ReportMetrics):String{
    val date=m.window.start
    return when(m.window.period){
        ReportPeriod.DAILY->"day:$date"
        ReportPeriod.WEEKLY->String.format(Locale.ROOT,"week:%04d-W%02d",date.get(WeekFields.ISO.weekBasedYear()),date.get(WeekFields.ISO.weekOfWeekBasedYear()))
        ReportPeriod.MONTHLY->"month:"+date.toString().take(7)
    }
}
internal fun localFactFingerprint(m:ReportMetrics):String{
    // This digest includes actual values, and is retained exclusively in encrypted local storage.
    val data=JSONArray().put(reportPeriodKey(m)).put(m.asOf.toString())
    ReportExplanation.facts(m).forEach{(k,v)->data.put(JSONArray().put(k).put(v))}
    return MessageDigest.getInstance("SHA-256").digest(data.toString().toByteArray(Charsets.UTF_8))
        .joinToString(""){"%02x".format(it.toInt() and 255)}
}
internal data class SavedReportSelection(val periodKey:String,val fingerprint:String,val factIds:List<String>){
    init{
        require(periodKey.matches(Regex("(day:[0-9]{4}-[0-9]{2}-[0-9]{2}|week:[0-9]{4}-W[0-9]{2}|month:[0-9]{4}-[0-9]{2})")))
        require(fingerprint.matches(Regex("[a-f0-9]{64}")))
        require(factIds.isNotEmpty()&&factIds.size<=7&&factIds.count{it!="safety"}<=6&&factIds.distinct().size==factIds.size&&
            factIds.all{it in setOf("workout","sets","coverage","weight","weight_change","sleep","water","condition","nutrition","safety")})
    }
    fun matches(m:ReportMetrics)=periodKey==reportPeriodKey(m)&&fingerprint==localFactFingerprint(m)
    fun encode()=JSONObject().put("schema",1).put("period",periodKey).put("fingerprint",fingerprint).put("factIds",JSONArray(factIds)).toString()
    companion object{
        fun decode(raw:String):SavedReportSelection{
            val j=JSONObject(raw);require(j.getInt("schema")==1)
            val ids=j.getJSONArray("factIds");require(ids.length() in 1..7)
            return SavedReportSelection(j.getString("period"),j.getString("fingerprint"),(0 until ids.length()).map{ids.getString(it)})
        }
    }
}
