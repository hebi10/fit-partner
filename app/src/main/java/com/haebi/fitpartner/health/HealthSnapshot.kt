package com.haebi.fitpartner.health

import org.json.JSONObject
import java.time.LocalDate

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
                .put("estimateRange",n(it.estimateRange?.let{r->JSONObject().put("lower",nutrients(r.lower)).put("upper",nutrients(r.upper))}))
        })).toString()
    fun meal(raw:String):MealRecord{
        val j=JSONObject(raw);require(j.getInt("schema")==1)
        val nutrition=if(j.isNull("nutrition"))null else j.getJSONObject("nutrition").let{
            NutritionEntry(parseNutrients(it.getJSONObject("original")),NutritionSource.valueOf(it.getString("source")),
                if(it.isNull("correction"))null else parseNutrients(it.getJSONObject("correction")),
                it.optJSONObject("estimateRange")?.let{r->NutritionRange(parseNutrients(r.getJSONObject("lower")),parseNutrients(r.getJSONObject("upper")))})
        }
        return MealRecord(j.getString("id"),LocalDate.parse(j.getString("date")),j.getString("zone"),
            MealType.valueOf(j.getString("type")),j.getString("name"),j.intOrNull("amount"),nutrition)
    }
}
