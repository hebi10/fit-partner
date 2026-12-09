package com.haebi.fitpartner.catalog

import org.junit.Assert.*
import org.junit.Test

class ExerciseCatalogTest {
    private fun fixture(ready: Boolean = true): ExerciseCatalog {
        val records = (0 until 50).map { i ->
            ExerciseRecord("test-$i","운동 $i",listOf("Exercise $i"),"push",setOf("chest"),
                if (i==1) setOf("dumbbell") else emptySet(), if (i==2) Difficulty.ADVANCED else Difficulty.BEGINNER,
                listOf("synthetic cue"),"synthetic breath",listOf("synthetic warning"),setOf("shoulder"),
                if (i==0) listOf("test-1","test-2","test-3") else emptyList(),setOf("fixture"),
                if (ready) "approved" else "pending",if (ready) "2026-12-09" else null,if (ready) "TEST ONLY" else null)
        }
        return ExerciseCatalog(1,"synthetic-test",ready,setOf("shoulder","knee"),setOf("fixture"),records)
    }
    private val ctx=ExerciseContext(setOf("dumbbell"),Difficulty.BEGINNER,emptySet(),false)

    @Test fun searchNormalizesKoreanEnglishAndFilters() {
        val c=fixture(false)
        assertTrue(c.search("운 동 1").any { it.id=="test-1" })
        assertTrue(c.search("EXERCISE 1",equipment="dumbbell").all { it.id=="test-1" })
        assertEquals(50,c.count)
        assertTrue(c.search("missing").isEmpty())
    }

    @Test fun unreviewedNeverReturnsGuidanceOrAlternatives() {
        val c=fixture(false)
        assertTrue(c.search().none { it.reviewed })
        assertFalse(c.eligibleForPlan("test-0",ctx))
        assertNull(c.guidance("test-0",ctx))
        assertTrue(c.alternatives("test-0",ctx).isEmpty())
    }

    @Test fun reviewedSyntheticFixtureStillEnforcesEquipmentAndDifficulty() {
        val c=fixture()
        assertEquals(listOf("test-1","test-3"),c.alternatives("test-0",ctx).map { it.id })
        assertFalse(c.eligibleForPlan("test-1",ctx.copy(availableEquipment=emptySet())))
        assertFalse(c.eligibleForPlan("test-2",ctx))
        assertFalse(c.eligibleForPlan("unknown",ctx))
    }

    @Test fun symptomsAndUnknownRestrictionsFailClosed() {
        val c=fixture()
        for (bad in listOf(ctx.copy(activeSymptoms=null),ctx.copy(activeSymptoms=true),
            ctx.copy(restrictions=setOf("unknown")),ctx.copy(restrictions=setOf("shoulder")))) {
            assertFalse(c.eligibleForPlan("test-0",bad))
            assertTrue(c.alternatives("test-0",bad).isEmpty())
        }
    }
}
