package com.haebi.fitpartner.session

import org.junit.Assert.*
import org.junit.Test

class SessionEngineTest {
    private val plan=SessionPlan("fixture-plan","fixture-catalog",listOf(
        PlannedExercise("fixture-a",2,60),PlannedExercise("fixture-b",1,90)))
    private val zero=ClockReading(0,"boot-a")
    private val record=SetResult(10,100,5)
    private fun initial()=SessionState.create("fixture-session",plan)
    private fun act(s:SessionState,a:SessionAction,t:ClockReading=zero)=SessionEngine.reduce(s,a,s.revision,t)
    private fun state(s:SessionState,a:SessionAction,t:ClockReading=zero)=act(s,a,t).also{assertNull(it.rejection)}.state
    private fun active():SessionState=state(state(state(initial(),SessionAction.Start(false)),SessionAction.WarmupDone),SessionAction.BeginSet(false))
    private fun resting()=active().let{state(it,SessionAction.FinishSet(requireNotNull(it.expectedSetId),record))}

    @Test fun explicitSafetyAndWarmupBeforeFirstSet(){
        val s=initial()
        assertEquals("safety_check_required",act(s,SessionAction.Start(null)).rejection)
        assertEquals(Phase.SAFETY_STOP,state(s,SessionAction.Start(true)).phase)
        assertEquals("invalid_phase",act(s,SessionAction.BeginSet(false)).rejection)
        assertEquals(Phase.SET_ACTIVE,active().phase)
    }
    @Test fun completionIsExplicitAndDuplicateNeverCreatesAnotherSet(){
        val s=active();val a=SessionAction.FinishSet(requireNotNull(s.expectedSetId),record)
        val r=state(s,a)
        assertEquals(1,r.completed.size);assertEquals(Phase.REST,r.phase)
        assertEquals("stale_revision",SessionEngine.reduce(r,a,s.revision,zero).rejection)
        assertEquals("invalid_phase",act(r,a).rejection)
        assertEquals(1,r.completed.size);assertEquals(2,r.setNumber)
    }
    @Test fun timerDoesNotAutomaticallyStartNextSet(){
        val s=resting()
        assertEquals(1_000L,SessionEngine.remainingRest(s,ClockReading(59_000,"boot-a")))
        assertEquals(s,state(s,SessionAction.RestTick,ClockReading(59_000,"boot-a")))
        val ready=state(s,SessionAction.RestTick,ClockReading(60_000,"boot-a"))
        assertEquals(Phase.INTRO,ready.phase);assertEquals(1,ready.completed.size)
        assertEquals(Phase.SET_ACTIVE,state(ready,SessionAction.BeginSet(false)).phase)
    }
    @Test fun pauseAndResumePreserveRemainingTime(){
        val paused=state(resting(),SessionAction.Pause,ClockReading(20_000,"boot-a"))
        assertEquals(40_000L,paused.restRemainingMs)
        assertEquals("safety_check_required",act(paused,SessionAction.Resume(null)).rejection)
        val resumed=state(paused,SessionAction.Resume(false),ClockReading(100_000,"boot-a"))
        assertEquals(140_000L,resumed.restDeadlineMs)
        assertEquals(Phase.INTRO,state(resumed,SessionAction.RestTick,ClockReading(140_000,"boot-a")).phase)
    }
    @Test fun rebootAndInterruptedSetRequireExplicitRecovery(){
        val interrupted=state(resting(),SessionAction.Recover,ClockReading(10,"boot-b"))
        assertEquals(Phase.INTERRUPTED,interrupted.phase)
        assertEquals(60_000L,interrupted.restRemainingMs)
        assertEquals(Phase.REST,state(interrupted,SessionAction.Resume(false),ClockReading(100,"boot-b")).phase)
        val set=state(active(),SessionAction.Recover)
        assertTrue(set.completed.isEmpty())
        assertEquals(Phase.INTRO,state(set,SessionAction.Resume(false)).phase)
    }
    @Test fun riskStopsEvenStaleAndCannotResume(){
        val s=resting()
        val stopped=SessionEngine.reduce(s,SessionAction.SafetyStop,0,zero).state
        assertEquals(Phase.SAFETY_STOP,stopped.phase)
        assertEquals(1,stopped.completed.size)
        assertNull(stopped.restDeadlineMs)
        assertEquals("terminal",act(stopped,SessionAction.Resume(false)).rejection)
    }
    @Test fun skippedExercisesAndAbortedSessionsAreNotFalselyCompleted(){
        val ready=state(state(initial(),SessionAction.Start(false)),SessionAction.WarmupDone)
        val skipped=state(ready,SessionAction.SkipExercise)
        assertEquals(setOf("fixture-a"),skipped.skipped)
        assertTrue(skipped.completed.isEmpty())
        val aborted=state(skipped,SessionAction.Abort)
        assertEquals(Phase.ABORTED,aborted.phase)
        assertEquals("terminal",act(aborted,SessionAction.Start(false)).rejection)
    }
    @Test fun completingFinalSetRequiresCooldown(){
        var s=resting()
        s=state(s,SessionAction.RestTick,ClockReading(60_000,"boot-a"))
        s=state(s,SessionAction.BeginSet(false));s=state(s,SessionAction.FinishSet(requireNotNull(s.expectedSetId),record))
        s=state(s,SessionAction.RestTick,ClockReading(60_000,"boot-a"))
        s=state(s,SessionAction.BeginSet(false));s=state(s,SessionAction.FinishSet(requireNotNull(s.expectedSetId),record))
        assertEquals(Phase.COOLDOWN,s.phase);assertEquals(3,s.completed.size)
        assertEquals(Phase.COMPLETE,state(s,SessionAction.CooldownDone).phase)
    }
    @Test fun persistenceConflictDoesNotAcknowledgeSet(){
        val original=active()
        val store=object:SessionStore{
            override fun load(sessionId:String)=original
            override fun compareAndSet(sessionId:String,expectedRevision:Long,state:SessionState)=false
        }
        val controller=SessionController(store)
        assertTrue(runCatching{controller.dispatch(original.sessionId,original.revision,SessionAction.FinishSet(requireNotNull(original.expectedSetId),record),zero)}.isFailure)
        assertTrue(original.completed.isEmpty())
    }
    @Test fun timerExtensionIsBounded(){
        val s=resting()
        assertEquals("invalid_extension",act(s,SessionAction.ExtendRest(61)).rejection)
        val extended=state(s,SessionAction.ExtendRest(30))
        assertEquals(90_000L,extended.restRemainingMs)
    }
}
