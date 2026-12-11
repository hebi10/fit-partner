package com.haebi.fitpartner.runtime

import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RuntimeNutritionClientTest{
    @Test fun mealAndReportPayloadsAndStrictResponses()=runBlocking{
        var bad=false
        val client=RuntimeNutritionClient(object:RuntimeTransport{
            override suspend fun call(uid:String,route:RuntimeRoute,body:JSONObject?):JSONObject{
                assertEquals("fixture-owner",uid)
                val input=requireNotNull(body)
                return when(route){
                    RuntimeRoute.MEAL_TEXT->{
                        assertEquals(setOf("foodName","amountGrams","requestKey","foodOnlyConfirmed"),input.keys().asSequence().toSet())
                        assertEquals("합성 식단",input.getString("foodName"))
                        assertTrue(input.getBoolean("foodOnlyConfirmed"))
                        JSONObject().put("status","settled").put("replay",false).put("estimate",
                            JSONObject().put("status","estimated").put("estimated",true).put("requiresUserConfirmation",true)
                                .put("kcalMin",180).put("kcalMax",if(bad)9000 else 260)
                                .put("proteinMinG",30).put("proteinMaxG",40).put("carbMinG",0).put("carbMaxG",5)
                                .put("fatMinG",3).put("fatMaxG",10))
                    }
                    RuntimeRoute.LOCAL_REPORT->{
                        assertEquals(setOf("periodKey","factIds","requestKey"),input.keys().asSequence().toSet())
                        JSONObject().put("status","settled").put("replay",false)
                            .put("factIds",JSONArray(listOf(if(bad)"unknown" else "sleep","safety")))
                    }
                    else->error("Unexpected route")
                }
            }
        })
        val key="fixture-request-01"
        val range=requireNotNull(client.meal("fixture-owner","합성 식단",150,key).range)
        assertEquals(220,range.midpoint().energyKcal)
        assertEquals(350,range.midpoint().proteinDeciGrams)
        assertEquals(listOf("sleep","safety"),client.report("fixture-owner","week:2026-W50",listOf("sleep","safety"),key).ids)
        bad=true
        assertFalse(runCatching{client.meal("fixture-owner","합성 식단",150,key)}.isSuccess)
        assertFalse(runCatching{client.report("fixture-owner","week:2026-W50",listOf("sleep","safety"),key)}.isSuccess)
        Unit
    }
}
