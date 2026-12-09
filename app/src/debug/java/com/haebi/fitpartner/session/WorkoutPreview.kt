package com.haebi.fitpartner.session

import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.CancellationException
import java.util.UUID

private fun Cue.label() = when (this) {
    Cue.WARMUP -> "준비 단계입니다."
    Cue.EXERCISE_INTRO -> "다음 테스트 세트를 확인해 주세요."
    Cue.SET_START -> "테스트 세트가 시작되었습니다."
    Cue.REST_START -> "휴식 타이머가 시작되었습니다."
    Cue.REST_FINISHED -> "휴식이 끝났습니다. 다음 세트는 직접 시작해 주세요."
    Cue.PAUSED -> "일시정지했습니다."
    Cue.RECOVERY_REQUIRED -> "안전 확인 후 다시 시작해 주세요."
    Cue.COOLDOWN -> "정리 단계입니다."
    Cue.COMPLETE -> "테스트 세션이 완료되었습니다."
    Cue.STOP -> "운동을 중단하세요. 증상이 있으면 적절한 도움을 받으세요."
    Cue.ABORTED -> "세션을 종료했습니다."
}

private class PreviewStore(initial: SessionState) : SessionStore {
    private var current = initial
    override fun load(sessionId: String) = current.takeIf { it.sessionId == sessionId }
    override fun compareAndSet(sessionId: String, expectedRevision: Long, state: SessionState): Boolean {
        if (current.sessionId != sessionId || current.revision != expectedRevision) return false
        current = state
        return true
    }
}

@Composable
fun WorkoutPreviewEntry() {
    var open by remember { mutableStateOf(false) }
    OutlinedButton(onClick={open=true},modifier=Modifier.fillMaxWidth().heightIn(min=48.dp).testTag("voice_preview_open")) {
        Text("음성·운동 진행 테스트")
    }
    if(open) Dialog(onDismissRequest={},properties=DialogProperties(dismissOnBackPress=false,dismissOnClickOutside=false,usePlatformDefaultWidth=false)){
        Surface(Modifier.fillMaxSize()) { PersistentWorkoutScreen(onClose={open=false}) }
    }
}

@Composable
internal fun WorkoutPreviewContent(onClose: () -> Unit, enableTts: Boolean = true, restored:SessionState?=null, persistence:PersistentWorkout?=null) {
    val context=LocalContext.current.applicationContext
    val lifecycle=LocalLifecycleOwner.current.lifecycle
    val initial=remember {
        restored ?: SessionState.create("fixture-${UUID.randomUUID()}",SessionPlan("fixture-plan","fixture-only",
            listOf(PlannedExercise("fixture-a",2,30),PlannedExercise("fixture-b",1,30))))
    }
    val controller=remember { SessionController(PreviewStore(initial)) }
    val boot=remember { UUID.randomUUID().toString() }
    fun now()=persistence?.now() ?: ClockReading(SystemClock.elapsedRealtime(),boot)
    var state by remember { mutableStateOf(initial) }
    var voiceOn by remember { mutableStateOf(false) }
    var voiceReady by remember { mutableStateOf(false) }
    var coach by remember { mutableStateOf<LocalCoach?>(null) }
    var message by remember { mutableStateOf(if(restored?.phase==Phase.INTERRUPTED)"이전 테스트 세션을 복구했습니다. 안전 확인 후 재개하세요." else "시작 전 안전 확인이 필요합니다.") }
    var remaining by remember { mutableLongStateOf(0L) }
    var safe by remember { mutableStateOf(false) }
    val scope=rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var blocked by remember { mutableStateOf(false) }
    var stopPending by remember { mutableStateOf<SessionAction?>(null) }
    var closePending by remember { mutableStateOf(false) }
    fun send(action:SessionAction, announce:Boolean=true){
        val urgent=action==SessionAction.SafetyStop||action==SessionAction.Abort||action==SessionAction.Pause
        if(urgent)coach?.stop()
        if(blocked)return
        if(busy){
            if(urgent && (stopPending!=SessionAction.SafetyStop || action==SessionAction.SafetyStop))stopPending=action
            return
        }
        busy=true
        scope.launch {
            try{
                var next=action
                var speak=announce
                do{
                    val result=if(persistence!=null)persistence.dispatch(state,next) else controller.dispatch(state.sessionId,state.revision,next,now())
                    state=result.state
                    remaining=SessionEngine.remainingRest(state,now())
                    if(result.rejection!=null)message="현재 단계에서 진행할 수 없습니다."
                    result.cue?.let{
                        message=it.label()
                        if(speak&&stopPending==null&&!closePending&&voiceOn&&voiceReady)coach?.speak(message)
                    }
                    val pending=stopPending
                    stopPending=null
                    if(pending==null||state.terminal)break
                    next=pending;speak=false
                }while(true)
            }catch(e:CancellationException){throw e}
            catch(_:Exception){
                coach?.stop();blocked=true;message="저장에 실패했습니다. 운동 안내를 중단합니다. 화면을 다시 열어 기록을 확인하세요."
            }finally{
                busy=false
                if(closePending)onClose()
            }
        }
    }
    fun pauseIfActive(){
        coach?.stop()
        if(busy||state.phase in setOf(Phase.WARMUP,Phase.INTRO,Phase.SET_ACTIVE,Phase.REST,Phase.COOLDOWN)){
            send(SessionAction.Pause,false);safe=false
        }
    }
    DisposableEffect(lifecycle,enableTts){
        val local=if(enableTts) LocalCoach(context,{voiceReady=it},{pauseIfActive()}) else null
        coach=local
        val observer=LifecycleEventObserver { _,event -> if(event==Lifecycle.Event.ON_STOP)pauseIfActive() }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer);local?.close();coach=null }
    }
    LaunchedEffect(state.phase,state.restDeadlineMs){
        while(state.phase==Phase.REST&&!blocked){
            send(SessionAction.RestTick)
            if(state.phase==Phase.REST)delay(250)
        }
    }
    fun close(){
        coach?.stop()
        if(blocked||state.terminal||(!busy&&state.phase in setOf(Phase.IDLE,Phase.PAUSED,Phase.INTERRUPTED))){onClose();return}
        closePending=true;pauseIfActive()
    }
    BackHandler { close() }
    Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement=Arrangement.spacedBy(12.dp)){
        Text("음성 트레이닝 테스트",style=MaterialTheme.typography.headlineSmall)
        Text("합성 데이터 전용입니다. 실제 운동을 수행하거나 건강정보를 입력하지 마세요. 화면 이탈·백그라운드에서는 음성을 정지합니다. 현재 기록은 "+(if(persistence!=null)"로컬 테스트 DB에 저장됩니다." else "메모리에만 유지됩니다."))
        Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
            Switch(checked=voiceOn,onCheckedChange={voiceOn=it;if(!it)coach?.stop()},enabled=voiceReady)
            Text(if(voiceReady)"기기 내 한국어 음성" else "텍스트 안내 (오프라인 음성 미설치 또는 초기화 중)")
        }
        Text(message,modifier=Modifier.testTag("voice_message"))
        Text("단계: "+state.phase.name,modifier=Modifier.testTag("voice_phase"))
        Text("완료 테스트 세트: "+state.completed.size)
        if(state.phase in setOf(Phase.IDLE,Phase.INTRO,Phase.PAUSED,Phase.INTERRUPTED)){
            Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                Checkbox(checked=safe,onCheckedChange={safe=it},modifier=Modifier.testTag("voice_safe"))
                Text("테스트 안전 확인")
            }
        }
        if(!blocked) when(state.phase){
            Phase.IDLE -> PreviewButton("테스트 시작","voice_start",safe){send(SessionAction.Start(if(safe)false else null));safe=false}
            Phase.WARMUP -> PreviewButton("준비 단계 완료","voice_warmup"){send(SessionAction.WarmupDone);safe=false}
            Phase.INTRO -> {
                Text("가상 운동 ${state.exerciseIndex+1} · 세트 ${state.setNumber}")
                PreviewButton("테스트 세트 시작","voice_begin_set",safe){send(SessionAction.BeginSet(if(safe)false else null));safe=false}
                PreviewButton("가상 종목 건너뛰기","voice_skip"){send(SessionAction.SkipExercise);safe=false}
            }
            Phase.SET_ACTIVE -> PreviewButton("테스트 세트 기록","voice_finish_set"){state.expectedSetId?.let{send(SessionAction.FinishSet(it,SetResult(10,null,null)))}}
            Phase.REST -> {
                Text("남은 휴식 ${(remaining+999)/1000}초",style=MaterialTheme.typography.headlineMedium,modifier=Modifier.testTag("voice_rest"))
                PreviewButton("휴식 15초 추가","voice_extend"){send(SessionAction.ExtendRest(15))}
            }
            Phase.PAUSED,Phase.INTERRUPTED -> PreviewButton("안전 확인 후 재개","voice_resume",safe){send(SessionAction.Resume(if(safe)false else null));safe=false}
            Phase.COOLDOWN -> PreviewButton("정리 단계 완료","voice_complete"){send(SessionAction.CooldownDone)}
            Phase.COMPLETE,Phase.SAFETY_STOP,Phase.ABORTED -> Text("종료된 세션은 다시 시작할 수 없습니다.",modifier=Modifier.testTag("voice_terminal"))
        }
        if(!blocked&&state.phase in setOf(Phase.WARMUP,Phase.INTRO,Phase.SET_ACTIVE,Phase.REST,Phase.COOLDOWN))
            PreviewButton("일시정지","voice_pause"){pauseIfActive()}
        if(!state.terminal&&!blocked) PreviewButton("위험 신호로 중단","voice_stop"){send(SessionAction.SafetyStop);safe=false}
        OutlinedButton(onClick={close()},modifier=Modifier.fillMaxWidth().heightIn(min=48.dp).testTag("voice_close")){Text("닫기")}
    }
}

@Composable private fun PreviewButton(label:String,tag:String,enabled:Boolean=true,onClick:()->Unit){
    Button(onClick=onClick,enabled=enabled,modifier=Modifier.fillMaxWidth().heightIn(min=48.dp).testTag(tag)){Text(label)}
}

@Composable
private fun PersistentWorkoutScreen(onClose:()->Unit){
    val context=LocalContext.current.applicationContext
    val adapter=remember{PersistentWorkout(context)}
    var state by remember{mutableStateOf<SessionState?>(null)}
    var failed by remember{mutableStateOf(false)}
    LaunchedEffect(adapter){
        try{state=adapter.open()}catch(e:CancellationException){throw e}catch(_:Exception){failed=true}
    }
    val loaded=state
    if(loaded!=null)WorkoutPreviewContent(onClose=onClose,restored=loaded,persistence=adapter)
    else Column(Modifier.fillMaxSize().padding(20.dp),verticalArrangement=Arrangement.spacedBy(12.dp)){
        Text(if(failed)"저장된 테스트 세션을 불러오지 못했습니다." else "테스트 운동 기록 불러오는 중")
        if(!failed)CircularProgressIndicator()
        OutlinedButton(onClick=onClose){Text("닫기")}
    }
}
