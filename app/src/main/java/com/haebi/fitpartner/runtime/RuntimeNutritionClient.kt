package com.haebi.fitpartner.runtime

import com.haebi.fitpartner.health.Nutrients
import com.haebi.fitpartner.health.NutritionRange
import com.haebi.fitpartner.report.ReportPeriod
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.text.Normalizer

internal data class AiRecordAccess(val client:RuntimeNutritionClient,val account:RuntimeAccountStatus){
    private val entitled get()=account.registered&&account.aiConsent&&account.serviceState in
        setOf("trial_active","paid_active","paid_grace","paid_canceled")
    val canMeal get()=entitled&&"mealText" in account.features
    fun canReport(period:ReportPeriod)=entitled&&"reportSelection" in account.features&&
        (account.serviceState!="trial_active"||period==ReportPeriod.WEEKLY)
}
internal fun aiIntentKey(vararg fields:Any):String{
    val bytes=JSONArray(fields.toList()).toString().toByteArray(Charsets.UTF_8)
    return MessageDigest.getInstance("SHA-256").digest(bytes).joinToString(""){"%02x".format(it.toInt() and 255)}
}
internal fun normalizedFood(name:String):String?{
    val value=Normalizer.normalize(name.trim(),Normalizer.Form.NFC)
    return value.takeIf{it.length in 1..80&&it.matches(Regex("[\\p{L}\\p{N} ()+.,%&·/\\-]+"))&&it.any(Char::isLetter)}
}
internal data class MealEstimateResult(val status:String,val range:NutritionRange?=null,val insufficient:Boolean=false)
internal data class ReportSelectionResult(val status:String,val ids:List<String>?=null)

/** Responses contain only structured ranges / selected fact IDs. No provider free text or numeric report values. */
class RuntimeNutritionClient(private val transport:RuntimeTransport){
    private fun JSONObject.keysAre(vararg keys:String)=require(this.keys().asSequence().toSet()==keys.toSet())
    private fun JSONObject.string(key:String)=get(key) as? String?:error("Invalid response")
    private fun JSONObject.integer(key:String):Int=when(val v=get(key)){
        is Int->v
        is Long->v.also{require(it in 0..Int.MAX_VALUE.toLong())}.toInt()
        else->error("Invalid number")
    }
    private fun JSONObject.status():String{
        require(opt("replay") is Boolean)
        return string("status").also{require(it in setOf("settled","reserved","unknown","released"))}
    }
    internal suspend fun meal(uid:String,name:String,grams:Int,key:String):MealEstimateResult{
        val food=requireNotNull(normalizedFood(name));require(grams in 1..2000&&key.matches(Regex("[A-Za-z0-9_-]{12,80}")))
        val value=transport.call(uid,RuntimeRoute.MEAL_TEXT,JSONObject().put("foodName",food).put("amountGrams",grams)
            .put("requestKey",key).put("foodOnlyConfirmed",true))
        return decodeMealEstimate(value)
    }
    internal suspend fun mealPhoto(uid:String,photoId:String,revision:Long,key:String):MealEstimateResult{
        require(photoId.matches(Regex("[a-f0-9]{64}"))&&revision in 1..1_000_000_000_000L&&key.matches(Regex("[A-Za-z0-9_-]{12,80}")))
        return decodeMealEstimate(transport.call(uid,RuntimeRoute.MEAL_PHOTO,JSONObject().put("photoId",photoId)
            .put("photoRevision",revision).put("requestKey",key).put("aiConsentVersion","v1").put("foodOnlyConfirmed",true)))
    }
    private fun decodeMealEstimate(value:JSONObject):MealEstimateResult{
        val status=value.status()
        if(status!="settled"){value.keysAre("status","replay");return MealEstimateResult(status)}
        if(!value.has("estimate")){value.keysAre("status","replay");require(value.opt("replay")==true);return MealEstimateResult(status)}
        value.keysAre("status","replay","estimate")
        if(value.isNull("estimate"))return MealEstimateResult(status)
        val e=value.getJSONObject("estimate")
        require(e.opt("estimated")==true)
        if(e.string("status")=="insufficient"){
            e.keysAre("status","estimated","requiresManualEntry");require(e.opt("requiresManualEntry")==true)
            return MealEstimateResult(status,insufficient=true)
        }
        e.keysAre("status","estimated","requiresUserConfirmation","kcalMin","kcalMax","proteinMinG","proteinMaxG","carbMinG","carbMaxG","fatMinG","fatMaxG")
        require(e.string("status")=="estimated"&&e.opt("requiresUserConfirmation")==true)
        fun g(key:String,max:Int)=e.integer(key).also{require(it in 0..max)}*10
        val range=NutritionRange(
            Nutrients(e.integer("kcalMin"),g("proteinMinG",300),g("carbMinG",500),g("fatMinG",250)),
            Nutrients(e.integer("kcalMax"),g("proteinMaxG",300),g("carbMaxG",500),g("fatMaxG",250))
        )
        return MealEstimateResult(status,range)
    }
    internal suspend fun report(uid:String,period:String,available:List<String>,key:String):ReportSelectionResult{
        val known=setOf("workout","sets","coverage","weight","weight_change","sleep","water","condition","nutrition","safety")
        require(available.isNotEmpty()&&available.distinct().size==available.size&&available.all{it in known})
        require(key.matches(Regex("[A-Za-z0-9_-]{12,80}")))
        val value=transport.call(uid,RuntimeRoute.LOCAL_REPORT,JSONObject().put("periodKey",period)
            .put("factIds",JSONArray(available)).put("requestKey",key))
        val status=value.status()
        if(status!="settled"||!value.has("factIds")){value.keysAre("status","replay");return ReportSelectionResult(status)}
        value.keysAre("status","replay","factIds")
        if(value.isNull("factIds"))return ReportSelectionResult(status)
        val a=value.getJSONArray("factIds");require(a.length() in 1..7)
        val ids=(0 until a.length()).map{a.get(it) as? String?:error("Invalid fact ID")}
        require(ids.distinct().size==ids.size&&ids.count{it!="safety"}<=6&&ids.all{it in available})
        return ReportSelectionResult(status,ids)
    }
}
