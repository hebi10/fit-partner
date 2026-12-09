package com.haebi.fitpartner.catalog

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CatalogAssetTest {
    @Test fun canonicalBundledCatalogLoadsAndDraftCannotBeRecommended() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val c = AndroidExerciseCatalogRepository(context).load()
        assertEquals(1,c.schemaVersion)
        assertEquals(66,c.count)
        assertFalse(c.releaseReady)
        assertTrue(c.search("벤치프레스").any { it.id=="bench-press" })
        assertTrue(c.search().none { it.reviewed })
        val profile=ExerciseContext(setOf("dumbbell","bench"),Difficulty.INTERMEDIATE,emptySet(),false)
        assertNull(c.guidance("dumbbell-bench-press",profile))
        assertTrue(c.alternatives("bench-press",profile).isEmpty())
    }

    @Test fun malformedCatalogFailsClosed() {
        assertTrue(runCatching { AndroidExerciseCatalogRepository.parseCatalog("{}") }.isFailure)
    }
}
