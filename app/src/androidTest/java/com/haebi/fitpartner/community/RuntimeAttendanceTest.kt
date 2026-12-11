package com.haebi.fitpartner.community

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.haebi.fitpartner.records.RuntimeRecordAccess
import com.haebi.fitpartner.runtime.RuntimeRoute
import com.haebi.fitpartner.runtime.RuntimeTransport
import com.haebi.fitpartner.runtime.RuntimeWorkoutFixture
import com.haebi.fitpartner.session.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDate

@RunWith(AndroidJUnit4::class)
class RuntimeAttendanceTest{
    @Test fun optedInLocalCommitsOnlyAndSafetyStopNeverCredits()=runBlocking{
        val uid="fixture-attendance-client"
        val day=RuntimeWorkoutFixture.verified(LocalDate.of(2026,12,11))
        val access=RuntimeRecordAccess(uid,{uid},{true})
        val calls=mutableListOf<String>()
        val id="a".repeat(64)
        var rev=1L
        var stage="warmup"
        fun response()=JSONObject().put("attemptId",id).put("revision",rev).put("state",stage)
            .put("completedSets",0).put("date","2026-12-11")
        val transport=object:RuntimeTransport{
            override suspend fun call(uid:String,route:RuntimeRoute,body:JSONObject?):JSONObject{
                val b=requireNotNull(body)
                return when(route){
                    RuntimeRoute.CHALLENGE_START->{
                        assertEquals(setOf("sessionId","planId","planDate","participationConfirmed"),b.keys().asSequence().toSet())
                        assertTrue(b.getBoolean("participationConfirmed"))
                        calls+="start";response()
                    }
                    RuntimeRoute.CHALLENGE_EVENT->{
                        assertEquals(setOf("attemptId","expectedRevision","event"),b.keys().asSequence().toSet())
                        assertEquals(rev,b.getLong("expectedRevision"));rev++
                        val e=b.getString("event");calls+=e
                        stage=when(e){"warmup","pause"->"ready";"begin"->"active";"cancel"->"canceled";else->error("Unexpected event")}
                        response()
                    }
                    else->error("Unexpected route")
                }
            }
        }
        val tracker=AttendanceTracker(RuntimeChallengeClient(transport),this,access,day,{1000L})
        var local=SessionState.create("fixture-session-attendance",day.sessionPlan)
        val clock=ClockReading(1000,"fixture-controller")
        fun act(action:SessionAction,confirmed:Boolean=true){
            val before=local;val transition=SessionEngine.reduce(local,action,local.revision,clock)
            assertNull(transition.rejection);local=transition.state
            tracker.afterLocalCommit(before,action,local,confirmed)
        }
        try{
            tracker.afterLocalCommit(local,SessionAction.Start(false),local,true);yield()
            assertTrue(calls.isEmpty())
            act(SessionAction.Start(false))
            withTimeout(5000){tracker.status.first{it==AttendanceTrackingState.TRACKING}}
            act(SessionAction.WarmupDone);act(SessionAction.BeginSet(false))
            act(SessionAction.Pause);act(SessionAction.Resume(false))
            act(SessionAction.BeginSet(false))
            act(SessionAction.SafetyStop)
            assertEquals(Phase.SAFETY_STOP,local.phase)
            withTimeout(5000){while(calls.lastOrNull()!="cancel")yield()}
            assertEquals(listOf("start","warmup","begin","pause","begin","cancel"),calls)
            assertEquals(0,local.completed.size)
            assertFalse(calls.contains("complete"))
        }finally{tracker.close()}
    }

    @Test fun nonParticipantAndTransportFailureDoNotCreateLocalCompletionOrChangeSafetyRules()=runBlocking{
        val uid="fixture-attendance-failure"
        val day=RuntimeWorkoutFixture.verified(LocalDate.of(2026,12,11))
        val access=RuntimeRecordAccess(uid,{uid},{true})
        var calls=0
        val transport=object:RuntimeTransport{
            override suspend fun call(uid:String,route:RuntimeRoute,body:JSONObject?):JSONObject{
                calls++;error("Synthetic network failure")
            }
        }
        val client=RuntimeChallengeClient(transport)
        val clock=ClockReading(1000,"fixture-controller")
        val idle=SessionState.create("fixture-session-failure",day.sessionPlan)
        val active=SessionEngine.reduce(idle,SessionAction.Start(false),idle.revision,clock).state
        val no=AttendanceTracker(client,this,access,day,{1000L})
        no.afterLocalCommit(idle,SessionAction.Start(false),active,false)
        yield();assertEquals(0,calls);no.close()
        val yes=AttendanceTracker(client,this,access,day,{1000L})
        try{
            yes.afterLocalCommit(idle,SessionAction.Start(false),active,true)
            withTimeout(5000){yes.status.first{it==AttendanceTrackingState.UNKNOWN}}
            assertEquals(1,calls)
            val stopped=SessionEngine.reduce(active,SessionAction.SafetyStop,active.revision,clock).state
            yes.afterLocalCommit(active,SessionAction.SafetyStop,stopped,true)
            assertEquals(Phase.SAFETY_STOP,stopped.phase)
            assertEquals(0,stopped.completed.size)
            yield();assertEquals(1,calls)
        }finally{yes.close()}
    }
}
