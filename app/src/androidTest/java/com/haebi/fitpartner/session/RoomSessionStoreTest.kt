package com.haebi.fitpartner.session

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.haebi.fitpartner.storage.DemoRecordDb
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class RoomSessionStoreTest {
    @Test fun persistsSetsAndRevisionAcrossDatabaseReopen()=runBlocking {
        withContext(Dispatchers.IO){
            val ctx=InstrumentationRegistry.getInstrumentation().targetContext
            val name="fp-demo-${UUID.randomUUID()}.db"
            val id="fixture-room-session"
            try {
                var db=DemoRecordDb.open(ctx,name)
                try{
                    val store=RoomSessionStore(db,"fixture-owner")
                    assertTrue(store.create(SessionState.create(id,SessionPlan("fixture-plan","fixture-catalog",listOf(PlannedExercise("fixture-a",2,60))))))
                    assertFalse(store.create(requireNotNull(store.load(id))))
                    val controller=SessionController(store)
                    val clock=ClockReading(100,"boot-a")
                    fun action(a:SessionAction)=controller.dispatch(id,requireNotNull(store.load(id)).revision,a,clock).state
                    action(SessionAction.Start(false));action(SessionAction.WarmupDone)
                    val active=action(SessionAction.BeginSet(false))
                    action(SessionAction.FinishSet(requireNotNull(active.expectedSetId),SetResult(9,100,5)))
                    assertNull(RoomSessionStore(db,"fixture-other").load(id))
                    assertFalse(store.compareAndSet(id,active.revision,requireNotNull(store.load(id))))
                }finally{db.close()}
                db=DemoRecordDb.open(ctx,name)
                try{
                    val store=RoomSessionStore(db,"fixture-owner");val restored=requireNotNull(store.load(id))
                    assertEquals(Phase.REST,restored.phase);assertEquals(1,restored.completed.size);assertEquals(9,restored.completed[0].result.reps)
                    val controller=SessionController(store)
                    val recovered=controller.dispatch(id,restored.revision,SessionAction.Recover,ClockReading(50,"boot-b")).state
                    assertEquals(Phase.INTERRUPTED,recovered.phase)
                    assertEquals(1,recovered.completed.size)
                    val aborted=controller.dispatch(id,recovered.revision,SessionAction.Abort,ClockReading(60,"boot-b")).state
                    assertTrue(store.deleteTerminal(id,aborted.revision))
                    assertNull(store.load(id));assertTrue(store.history().isEmpty())
                }finally{db.close()}
            }finally{ctx.deleteDatabase(name)}
        }
        Unit
    }
}
