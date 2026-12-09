package com.haebi.fitpartner.session

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class PersistentWorkoutTest {
    @Test fun reopenRestoresSavedSetAndRequiresExplicitRecovery()=runBlocking {
        val ctx=InstrumentationRegistry.getInstrumentation().targetContext
        val name="fp-demo-${UUID.randomUUID()}.db"
        try{
            var adapter=PersistentWorkout(ctx,name)
            var s=adapter.open()
            suspend fun send(a:SessionAction){s=adapter.dispatch(s,a).state}
            send(SessionAction.Start(false));send(SessionAction.WarmupDone);send(SessionAction.BeginSet(false))
            send(SessionAction.FinishSet(requireNotNull(s.expectedSetId),SetResult(10,null,null)))
            val id=s.sessionId
            adapter=PersistentWorkout(ctx,name);s=adapter.open()
            assertEquals(id,s.sessionId);assertEquals(Phase.INTERRUPTED,s.phase);assertEquals(1,s.completed.size)
            assertEquals("safety_check_required",adapter.dispatch(s,SessionAction.Resume(null)).rejection)
            send(SessionAction.Resume(false));send(SessionAction.Abort)
            assertEquals(Phase.ABORTED,s.phase)
            assertEquals(1,adapter.history().single().completed.size)
            assertTrue(adapter.deleteTerminal(s.sessionId,s.revision));assertTrue(adapter.history().isEmpty())
        }finally{ctx.deleteDatabase(name)}
        Unit
    }
}
