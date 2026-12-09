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
        Surface(Modifier.fillMaxSize()) { WorkoutPreviewContent(onClose={open=false}) }
    }
}

@Composable
internal fun WorkoutPreviewContent(onClose: () -> Unit, enableTts: Boolean = true) {
    val context=LocalContext.current.applicationContext
    val lifecycle=LocalLifecycleOwner.current.lifecycle
    val initial=remember {
        SessionState.create("fixture-${UUID.randomUUID()}",SessionPlan("fixture-plan","fixture-only",
            listOf(PlannedExercise("fixture-a",2,30),PlannedExercise("fixture-b",1,30))))
    }
    val controller=remember { SessionController(PreviewStore(initial)) }
    val boot=remember { UUID.randomUUID().toString() }
    fun now()=ClockReading(SystemClock.elapsedRealtime(),boot)
    var state by remember { mutableStateOf(initial) }
    var voiceOn by remember { mutableStateOf(false) }
    var voiceReady by remember { mutableStateOf(false) }
    var coach by remember { mutableStateOf<LocalCoach?>(null) }
    var message by remember { mutableStateOf("시작 전 안전 확인이 필요합니다.") }
    var remaining by remember { mutableLongStateOf(0L) }
    var safe by remember { mutableStateOf(false) }
    fun send(action: SessionAction, announce: Boolean = true) {
        if(action==SessionAction.SafetyStop||action==SessionAction.Abort||action==SessionAction.Pause)coach?.stop()
        val result=controller.dispatch(state.sessionId,state.revision,action,now())
        state=result.state
        remaining=SessionEngine.remainingRest(state,now())
        if(result.rejection!=null) message="현재 단계에서 진행할 수 없습니다. 안전 확인과 입력을 확인하세요."
        result.cue?.let {
            message=it.label()
            if(announce&&voiceOn&&voiceReady)coach?.speak(message)
        }
    }
    fun pauseIfActive(){
        coach?.stop()
        if(state.phase in setOf(Phase.WARMUP,Phase.INTRO,Phase.SET_ACTIVE,Phase.REST,Phase.COOLDOWN)){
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
        while(state.phase==Phase.REST){
            send(SessionAction.RestTick)
            if(state.phase==Phase.REST)delay(250)
        }
    }
    fun close(){coach?.stop();if(!state.terminal)send(SessionAction.Abort,false);onClose()}
    BackHandler { close() }
    Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement=Arrangement.spacedBy(12.dp)){
        Text("음성 트레이닝 테스트",style=MaterialTheme.typography.headlineSmall)
        Text("합성 데이터 전용입니다. 실제 운동을 수행하거나 건강정보를 입력하지 마세요. 화면 이탈·백그라운드에서는 음성을 정지합니다. 현재 기록은 메모리에만 유지됩니다.")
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
        when(state.phase){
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
        if(state.phase in setOf(Phase.WARMUP,Phase.INTRO,Phase.SET_ACTIVE,Phase.REST,Phase.COOLDOWN))
            PreviewButton("일시정지","voice_pause"){pauseIfActive()}
        if(!state.terminal) PreviewButton("위험 신호로 중단","voice_stop"){send(SessionAction.SafetyStop);safe=false}
        OutlinedButton(onClick={close()},modifier=Modifier.fillMaxWidth().heightIn(min=48.dp).testTag("voice_close")){Text("닫기")}
    }
}

@Composable private fun PreviewButton(label:String,tag:String,enabled:Boolean=true,onClick:()->Unit){
    Button(onClick=onClick,enabled=enabled,modifier=Modifier.fillMaxWidth().heightIn(min=48.dp).testTag(tag)){Text(label)}
}
