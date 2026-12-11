package com.haebi.fitpartner.community

import android.os.SystemClock
import com.haebi.fitpartner.records.RuntimeRecordAccess
import com.haebi.fitpartner.session.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

internal enum class AttendanceTrackingState(val label:String){
    IDLE(""),CONNECTING("출석 진행 확인 중 · 운동 기록은 기기에 별도로 저장합니다."),
    TRACKING("출석 진행 확인 중 · 안전하게 운동하세요."),
    FINALIZING("운동은 저장되었습니다. 출석 서버 확인 중입니다."),
    CREDITED("오늘의 앱 진행 출석이 서버에서 확인되었습니다."),
    CANCELED("이번 출석은 종료되었습니다. 저장한 운동 기록은 유지됩니다."),
    UNKNOWN("출석을 확인하지 못했습니다. 운동 기록은 유지되며, 주간 출석에서 확인할 수 있습니다.")
}
/** Local transition commits always precede network events. No remote wait in the workout reducer or safety stop.
 * Dialog-scoped, no offline replay, no health values, no background job after the controller closes.
 */
internal class AttendanceTracker(private val client:RuntimeChallengeClient,private val scope:CoroutineScope,
    private val access:RuntimeRecordAccess,private val day:VerifiedWorkoutDay,
    private val clock:()->Long=SystemClock::elapsedRealtime){
    private data class Signal(val event:AttendanceEvent,val at:Long)
    private val queue=Channel<Signal>(8)
    private val mutable=MutableStateFlow(AttendanceTrackingState.IDLE)
    val status=mutable.asStateFlow()
    private var job:Job?=null
    private var started=false
    private var terminal=false
    private fun authorized()=access.currentUid()==access.uid&&access.healthAllowed()
    private fun fail(){
        if(mutable.value !in setOf(AttendanceTrackingState.CREDITED,AttendanceTrackingState.CANCELED))
            mutable.value=AttendanceTrackingState.UNKNOWN
        terminal=true;queue.cancel();job?.cancel()
    }
    private fun start(state:SessionState){
        if(started||terminal||!authorized()||state.phase!=Phase.WARMUP||state.completed.isNotEmpty()||
            state.plan!=day.sessionPlan||state.plan.exercises.sumOf{it.sets}!=6)return
        started=true
        mutable.value=AttendanceTrackingState.CONNECTING
        val at=clock()
        job=scope.launch{
            try{
                check(authorized())
                var a=client.start(access.uid,state.sessionId,state.plan.id.removeSuffix("-"+day.date),day.date)
                check(authorized()&&clock()-at in 0..15_000)
                if(!terminal)mutable.value=AttendanceTrackingState.TRACKING
                for(signal in queue){
                    check(authorized()&&clock()-signal.at in 0..15_000)
                    a=client.event(access.uid,a,signal.event)
                    check(authorized())
                    if(a.state==AttendanceStage.COMPLETE){mutable.value=AttendanceTrackingState.CREDITED;break}
                    if(a.state==AttendanceStage.CANCELED){mutable.value=AttendanceTrackingState.CANCELED;break}
                    if(!terminal)mutable.value=AttendanceTrackingState.TRACKING
                }
            }catch(e:CancellationException){throw e}
            catch(_:Exception){mutable.value=AttendanceTrackingState.UNKNOWN}
            finally{terminal=true;queue.cancel()}
        }
    }
    fun afterLocalCommit(before:SessionState,action:SessionAction,after:SessionState,confirmed:Boolean){
        if(after.revision<=before.revision||after.sessionId!=before.sessionId||after.plan!=day.sessionPlan)return
        if(action is SessionAction.Start&&before.phase==Phase.IDLE&&confirmed){
            start(after);return
        }
        if(!started||terminal)return
        val event=when{
            after.phase in setOf(Phase.SAFETY_STOP,Phase.ABORTED,Phase.INTERRUPTED)||action==SessionAction.SkipExercise->AttendanceEvent.CANCEL
            action==SessionAction.WarmupDone->AttendanceEvent.WARMUP
            action is SessionAction.BeginSet&&after.phase==Phase.SET_ACTIVE->AttendanceEvent.BEGIN
            action is SessionAction.FinishSet&&after.completed.size==before.completed.size+1->AttendanceEvent.FINISH
            action==SessionAction.Pause->AttendanceEvent.PAUSE
            action==SessionAction.CooldownDone&&after.phase==Phase.COMPLETE&&after.completed.size==6&&after.skipped.isEmpty()->AttendanceEvent.COMPLETE
            after.terminal->AttendanceEvent.CANCEL
            else->null
        }?:return
        if(event==AttendanceEvent.CANCEL||event==AttendanceEvent.COMPLETE){
            terminal=true
            mutable.value=if(event==AttendanceEvent.COMPLETE)AttendanceTrackingState.FINALIZING else AttendanceTrackingState.CANCELED
        }
        if(!queue.trySend(Signal(event,clock())).isSuccess)fail()
    }
    fun close(){
        if(started)fail()else queue.cancel()
    }
}
