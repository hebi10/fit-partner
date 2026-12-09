package com.haebi.fitpartner.navigation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class AppTabTest {
    @Test fun orderMatchesProductSpec() {
        assertEquals(listOf("status", "community", "workout", "service", "settings"), AppTab.entries.map { it.key })
        assertEquals(listOf("S07", "S26", "S10", "S28", "S38"), AppTab.entries.map { it.screenId })
    }

    @Test fun defaultIsWorkoutAndInvalidStateFallsBack() {
        assertSame(AppTab.WORKOUT, AppTab.default)
        assertSame(AppTab.WORKOUT, AppTab.fromKey(null))
        assertSame(AppTab.WORKOUT, AppTab.fromKey("missing"))
    }

    @Test fun everyKeyRoundTripsAndIsUnique() {
        assertEquals(5, AppTab.entries.map { it.key }.toSet().size)
        AppTab.entries.forEach { assertSame(it, AppTab.fromKey(it.key)) }
    }
}
