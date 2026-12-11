package com.haebi.fitpartner.health

import org.junit.Assert.*
import org.junit.Test

class NutritionRangeTest{
    @Test fun midpointIsMarkedEstimateAndRangeIsNotMeasurement(){
        val range=NutritionRange(Nutrients(180,300,0,30),Nutrients(260,400,50,100))
        assertEquals(Nutrients(220,350,25,65),range.midpoint())
        val estimate=NutritionEntry(range.midpoint(),NutritionSource.AI_ESTIMATE,estimateRange=range)
        assertEquals(NutritionSource.AI_ESTIMATE,estimate.source)
        val corrected=estimate.copy(correction=Nutrients(200,350,20,70))
        assertEquals(range,corrected.estimateRange);assertEquals(NutritionSource.USER_CORRECTED,corrected.source)
        assertFalse(runCatching{NutritionEntry(range.midpoint(),NutritionSource.USER_ENTERED,estimateRange=range)}.isSuccess)
        assertFalse(runCatching{NutritionRange(range.upper,range.lower)}.isSuccess)
    }
}
