package com.haebi.fitpartner.runtime

import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate

class PlanIntentKeyTest{
    @Test fun stableAcrossSelectionOrderButDifferentForNewIntent(){
        val day=LocalDate.of(2026,12,10)
        val base=planIntentKey(1,day,listOf(0,2,4),true)
        assertTrue(base.matches(Regex("[a-f0-9]{64}")))
        assertEquals(base,planIntentKey(1,day,listOf(4,2,0),true))
        assertNotEquals(base,planIntentKey(2,day,listOf(0,2,4),true))
        assertNotEquals(base,planIntentKey(1,day.plusDays(1),listOf(0,2,4),true))
        assertNotEquals(base,planIntentKey(1,day,listOf(1,2,4),true))
        assertNotEquals(base,planIntentKey(1,day,listOf(0,2,4),false))
    }
}
