package com.haebi.fitpartner.session

import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.haebi.fitpartner.records.*
import com.haebi.fitpartner.community.RuntimeChallengeClient
import com.haebi.fitpartner.community.AttendanceTracker
import com.haebi.fitpartner.community.AttendanceTrackingState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.math.BigDecimal
import java.util.UUID

internal fun recordedSet(reps:String,weight:String,rpe:String):SetResult?=runCatching{
    fun integer(text:String):Int{
        require(text.matches(Regex("[0-9]{1,3}")))
        return text.toInt()
    }
    val kg=weight.takeIf{it.isNotBlank()}?.let{
        require(it.matches(Regex("[0-9]{1,3}([.][0-9])?")))
        BigDecimal(it).movePointRight(1).intValueExact()
    }
    SetResult(integer(reps),kg,rpe.takeIf{it.isNotBlank()}?.let(::integer))
}.getOrNull()

private val activePhases=setOf(Phase.WARMUP,Phase.INTRO,Phase.SET_ACTIVE,Phase.REST,Phase.COOLDOWN)
private fun phaseLabel(phase:Phase)=when(phase){
    Phase.IDLE->"운동 시작 전"
    Phase.WARMUP->"준비 운동"
    Phase.INTRO->"다음 세트 준비"
    Phase.SET_ACTIVE->"운동 중"
    Phase.REST->"휴식 중"
    Phase.PAUSED->"일시정지"
    Phase.INTERRUPTED->"안전 확인 후 재개"
    Phase.COOLDOWN->"정리 운동"
    Phase.COMPLETE->"운동 진행 완료"
    Phase.SAFETY_STOP->"위험 신호 중단"
    Phase.ABORTED->"운동 종료"
}
@Composable internal fun RuntimeGuidedSessionDialog(day:VerifiedWorkoutDay,access:RuntimeRecordAccess,zone:String,onClose:()->Unit,enableTts:Boolean=true,attendance:RuntimeChallengeClient?=null){
    val context=LocalContext.current.applicationContext
    val repo=remember(access.uid){RuntimeRecordRepository(context,access.uid,access.currentUid,access.healthAllowed)}
    // New controller lifetime deliberately requires an explicit safe resume.
    val boot=remember{UUID.randomUUID().toString()}
    fun now()=ClockReading(SystemClock.elapsedRealtime(),boot)
    var loaded by remember{mutableStateOf<RecordValue<GuidedSessionRecord>?>(null)}
    var failed by remember{mutableStateOf(false)}
    LaunchedEffect(day.sessionPlan.id,access.uid){
        try{loaded=repo.openGuidedSession(day,zone,now())}
        catch(e:CancellationException){throw e}
        catch(_:Exception){failed=true}
    }
    Dialog(onDismissRequest={},properties=DialogProperties(dismissOnBackPress=false,dismissOnClickOutside=false,
        usePlatformDefaultWidth=false,securePolicy=SecureFlagPolicy.SecureOn)){
        Surface(Modifier.fillMaxSize()){
            val record=loaded
            if(record!=null)GuidedSessionContent(day,access,repo,record,boot,onClose,enableTts,attendance)
            else Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).padding(20.dp),
                verticalArrangement=Arrangement.spacedBy(12.dp)){
                Text(if(failed)"저장된 운동 세션을 확인하지 못했습니다." else "운동 세션 불러오는 중")
                if(!failed)CircularProgressIndicator()
                OutlinedButton(onClick=onClose){Text("닫기")}
            }
        }
    }
}

@Composable private fun GuidedSessionContent(day:VerifiedWorkoutDay,access:RuntimeRecordAccess,repo:RuntimeRecordRepository,
    initial:RecordValue<GuidedSessionRecord>,boot:String,onClose:()->Unit,enableTts:Boolean,attendance:RuntimeChallengeClient?){
    val context=LocalContext.current.applicationContext
    val lifecycle=LocalLifecycleOwner.current.lifecycle
    val scope=rememberCoroutineScope()
    val focus=LocalFocusManager.current
    val keyboard=LocalSoftwareKeyboardController.current
    var record by remember{mutableStateOf(initial)}
    val state=record.value.state
    var message by remember{mutableStateOf(if(state.phase==Phase.INTERRUPTED)"이전 운동 기록을 복구했습니다. 안전 확인 후 재개하세요." else "")}
    var busy by remember{mutableStateOf(false)}
    var blocked by remember{mutableStateOf(false)}
    var foreground by remember{mutableStateOf(lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED))}
    var pending by remember{mutableStateOf<SessionAction?>(null)}
    var closing by remember{mutableStateOf(false)}
    var safe by remember{mutableStateOf(false)}
    var voiceReady by remember{mutableStateOf(false)}
    var voiceOn by remember{mutableStateOf(false)}
    var coach by remember{mutableStateOf<VerifiedSessionCoach?>(null)}
    var remaining by remember{mutableLongStateOf(0)}
    var reps by remember{mutableStateOf("")}
    var weight by remember{mutableStateOf("")}
    var rpe by remember{mutableStateOf("")}
    var joinChallenge by remember{mutableStateOf(false)}
    val tracker=remember(access.uid,initial.value.state.sessionId,attendance){attendance?.let{AttendanceTracker(it,scope,access,day)}}
    val tracking=tracker?.status?.collectAsState()?.value?:AttendanceTrackingState.IDLE
    DisposableEffect(tracker){onDispose{tracker?.close()}}
    fun now()=ClockReading(SystemClock.elapsedRealtime(),boot)
    fun authorized()=access.currentUid()==access.uid&&access.healthAllowed()
    fun urgent(action:SessionAction)=action==SessionAction.SafetyStop||action==SessionAction.Abort||action==SessionAction.Pause
    fun priority(action:SessionAction?)=when(action){
        SessionAction.SafetyStop->3
        SessionAction.Abort->2
        SessionAction.Pause->1
        else->0
    }
    fun send(action:SessionAction){
        if(urgent(action)){coach?.stop();safe=false}
        if(blocked)return
        if(!urgent(action)&&(!foreground||!authorized()))return
        if(busy){
            if(urgent(action)&&priority(action)>priority(pending))pending=action
            return
        }
        busy=true
        scope.launch{
            try{
                var next=action
                do{
                    val before=record.value.state
                    val updated=repo.dispatchGuidedSession(day,record,next,now())
                    record=updated.record
                    remaining=SessionEngine.remainingRest(record.value.state,now())
                    if(updated.transition.rejection!=null)message="현재 단계에서는 진행할 수 없습니다."
                    else{
                        if(record.value.state.revision>before.revision)tracker?.afterLocalCommit(before,next,record.value.state,joinChallenge)
                        if(next is SessionAction.FinishSet&&updated.transition.state.revision>initial.value.state.revision){
                            reps="";weight="";rpe=""
                        }
                        updated.transition.cue?.let{cue->
                            message=day.message(cue,updated.transition.state)
                            if(pending==null&&!closing&&foreground&&authorized()){
                                coach?.announce(updated.transition,voiceOn&&voiceReady)
                            }else coach?.stop()
                        }
                    }
                    val queued=pending
                    pending=null
                    if(queued==null||record.value.state.terminal)break
                    next=queued
                }while(true)
            }catch(e:CancellationException){coach?.stop();tracker?.close();throw e}
            catch(_:Exception){coach?.stop();tracker?.close();blocked=true;message="저장 또는 계정 상태를 확인하지 못했습니다. 운동 안내를 중단합니다. 다시 열어 저장된 기록을 확인하세요."}
            finally{busy=false;if(closing)onClose()}
        }
    }
    fun pauseIfActive(){
        coach?.stop();safe=false
        if(busy||record.value.state.phase in activePhases)send(SessionAction.Pause)
    }
    fun close(){
        coach?.stop();safe=false
        if(blocked||(!busy&&record.value.state.phase !in activePhases)){onClose();return}
        closing=true;pauseIfActive()
    }
    DisposableEffect(lifecycle,enableTts){
        val local=if(enableTts)VerifiedSessionCoach(context,day,{voiceReady=it},{pauseIfActive()})else null
        coach=local
        val observer=LifecycleEventObserver{_,event->
            when(event){
                Lifecycle.Event.ON_START->foreground=true
                Lifecycle.Event.ON_STOP->{foreground=false;pauseIfActive()}
                else->Unit
            }
        }
        lifecycle.addObserver(observer)
        onDispose{lifecycle.removeObserver(observer);local?.close();coach=null}
    }
    LaunchedEffect(state.phase,state.restDeadlineMs,state.revision,foreground){
        while(record.value.state.phase==Phase.REST&&foreground&&!blocked){
            remaining=SessionEngine.remainingRest(record.value.state,now())
            if((remaining==0L||record.value.state.restBootId!=boot)&&!busy){send(SessionAction.RestTick);break}
            delay(250)
        }
    }
    BackHandler{close()}
    val enabled=foreground&&!busy&&!blocked&&authorized()
    Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).imePadding()
        .verticalScroll(rememberScrollState()).padding(20.dp),verticalArrangement=Arrangement.spacedBy(12.dp)){
        Text("음성 운동 트레이닝",style=MaterialTheme.typography.headlineMedium)
        Text(day.date.toString()+" · "+phaseLabel(state.phase),modifier=Modifier.testTag("guided_phase"))
        if(day.date!=java.time.LocalDate.now(java.time.ZoneId.of(initial.value.zone)))Text("이전 날짜 운동입니다. 완료한 세트는 원래 운동 날짜로 기록됩니다.",style=MaterialTheme.typography.bodySmall)
        Text("실제 자세를 측정하지 않습니다. 통증이나 이상 증상이 있으면 즉시 운동을 중단하세요.")
        Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
            Switch(voiceOn,{voiceOn=it;if(!it)coach?.stop()},enabled=voiceReady&&foreground&&!blocked,modifier=Modifier.testTag("guided_voice"))
            Text(if(voiceReady)"기기 내 한국어 음성" else "텍스트 안내 · 오프라인 음성 준비 중 또는 미설치")
        }
        if(message.isNotBlank())Text(message,modifier=Modifier.testTag("guided_message"))
        Text("저장된 수행 세트 "+state.completed.size+"/"+state.plan.exercises.sumOf{it.sets},modifier=Modifier.testTag("guided_count"))
        if(tracker!=null&&state.phase==Phase.IDLE&&day.date==java.time.LocalDate.now(java.time.ZoneId.of(initial.value.zone))){
            Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                Checkbox(joinChallenge,{joinChallenge=it},enabled=enabled,modifier=Modifier.testTag("guided_attendance_opt_in"))
                Text("이번 운동의 앱 진행 기록을 주간 출석에 반영 (선택)")
            }
            Text("세트 완료 순서만 서버로 전송합니다. 중량·횟수·건강 수치는 보내지 않습니다. 출석보다 안전이 우선입니다.",style=MaterialTheme.typography.bodySmall)
        }
        if(tracking!=AttendanceTrackingState.IDLE)Text(tracking.label,modifier=Modifier.testTag("guided_attendance_status"))
        if(busy)LinearProgressIndicator(Modifier.fillMaxWidth())
        if(state.phase in setOf(Phase.IDLE,Phase.INTRO,Phase.PAUSED,Phase.INTERRUPTED)&&!blocked){
            Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                Checkbox(safe,{safe=it},enabled=enabled,modifier=Modifier.testTag("guided_safe"))
                Text("현재 통증 또는 이상 증상이 없음을 확인했습니다.")
            }
        }
        if(!blocked)when(state.phase){
            Phase.IDLE->GuidedButton("준비 운동 시작","guided_start",enabled&&safe){send(SessionAction.Start(false));safe=false}
            Phase.WARMUP->GuidedButton("준비 운동 완료","guided_warmup",enabled){send(SessionAction.WarmupDone);safe=false}
            Phase.INTRO->{
                val e=requireNotNull(day.exerciseAt(state.exerciseIndex))
                Text(e.name,style=MaterialTheme.typography.titleLarge)
                Text(state.setNumber.toString()+"/"+e.plan.sets+"세트 · 계획 "+e.plan.minReps+"~"+e.plan.maxReps+"회")
                Text(e.cue)
                GuidedButton("세트 시작","guided_begin",enabled&&safe){send(SessionAction.BeginSet(false));safe=false}
                OutlinedButton(onClick={send(SessionAction.SkipExercise);safe=false},enabled=enabled){Text("이번 종목 건너뛰기")}
            }
            Phase.SET_ACTIVE->{
                val e=requireNotNull(day.exerciseAt(state.exerciseIndex))
                Text(e.name+" · "+state.setNumber+"번째 세트",style=MaterialTheme.typography.titleLarge)
                Text("수행한 값만 입력하세요. 중량과 운동 강도는 선택 항목입니다.")
                OutlinedTextField(reps,{reps=it.take(3)},label={Text("실제 반복 횟수")},singleLine=true,enabled=enabled,
                    keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Number),modifier=Modifier.fillMaxWidth().testTag("guided_reps"))
                OutlinedTextField(weight,{weight=it.take(5)},label={Text("중량 (kg, 선택)")},singleLine=true,enabled=enabled,
                    keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Decimal),modifier=Modifier.fillMaxWidth().testTag("guided_weight"))
                OutlinedTextField(rpe,{rpe=it.take(2)},label={Text("자각 강도 (1~10, 선택)")},singleLine=true,enabled=enabled,
                    keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Number),modifier=Modifier.fillMaxWidth().testTag("guided_rpe"))
                GuidedButton("세트 저장","guided_finish",enabled){
                    val set=recordedSet(reps,weight,rpe)
                    val id=record.value.state.expectedSetId
                    if(set==null||id==null)message="반복 횟수와 선택 입력값을 확인해 주세요."
                    else{focus.clearFocus();keyboard?.hide();send(SessionAction.FinishSet(id,set))}
                }
            }
            Phase.REST->{
                Text("남은 휴식 "+(remaining+999)/1000+"초",style=MaterialTheme.typography.headlineLarge,modifier=Modifier.testTag("guided_rest"))
                GuidedButton("휴식 15초 추가","guided_extend",enabled){send(SessionAction.ExtendRest(15))}
            }
            Phase.PAUSED,Phase.INTERRUPTED->GuidedButton("안전 확인 후 재개","guided_resume",enabled&&safe){send(SessionAction.Resume(false));safe=false}
            Phase.COOLDOWN->GuidedButton("정리 운동 완료","guided_complete",enabled){send(SessionAction.CooldownDone)}
            Phase.COMPLETE,Phase.SAFETY_STOP,Phase.ABORTED->Text("운동 기록이 이 기기에 저장되었습니다.",modifier=Modifier.testTag("guided_terminal"))
        }
        if(!state.terminal&&!blocked){
            if(state.phase in activePhases)OutlinedButton(onClick={pauseIfActive()},enabled=foreground,modifier=Modifier.fillMaxWidth().heightIn(min=48.dp).testTag("guided_pause")){Text("일시정지")}
            Button(onClick={send(SessionAction.SafetyStop)},enabled=foreground,
                colors=ButtonDefaults.buttonColors(containerColor=MaterialTheme.colorScheme.error,contentColor=MaterialTheme.colorScheme.onError),
                modifier=Modifier.fillMaxWidth().heightIn(min=48.dp).testTag("guided_stop")){Text("위험 신호로 운동 중단")}
            OutlinedButton(onClick={send(SessionAction.Abort)},enabled=foreground&&!busy,modifier=Modifier.fillMaxWidth().heightIn(min=48.dp).testTag("guided_abort")){Text("운동 종료")}
        }
        OutlinedButton(onClick={close()},modifier=Modifier.fillMaxWidth().heightIn(min=48.dp).testTag("guided_close")){Text("닫기")}
    }
}
@Composable private fun GuidedButton(label:String,tag:String,enabled:Boolean,onClick:()->Unit){
    Button(onClick=onClick,enabled=enabled,modifier=Modifier.fillMaxWidth().heightIn(min=48.dp).testTag(tag)){Text(label)}
}
