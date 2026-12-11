package com.haebi.fitpartner.community

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import com.haebi.fitpartner.records.RuntimeRecordAccess
import com.haebi.fitpartner.records.recordDigest
import com.haebi.fitpartner.runtime.RuntimeAccountStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.time.LocalDate

@Composable internal fun RuntimeChallengeControls(account:RuntimeAccountStatus,access:RuntimeRecordAccess,
    client:RuntimeCommunityClient,outerBusy:Boolean,onRefresh:()->Unit){
    var open by remember{mutableStateOf(false)}
    if("workoutChallenge" !in account.features)return
    CommunityButton("주간 출석 챌린지","runtime_challenge_open",!outerBusy){open=true}
    if(open)Dialog(onDismissRequest={},properties=DialogProperties(usePlatformDefaultWidth=false,dismissOnBackPress=false,
        dismissOnClickOutside=false,securePolicy=SecureFlagPolicy.SecureOn)){
        Surface(Modifier.fillMaxSize()){
            RuntimeChallengeContent(account,access,client,outerBusy,onRefresh){open=false}
        }
    }
}
@Composable internal fun RuntimeChallengeContent(account:RuntimeAccountStatus,access:RuntimeRecordAccess,client:RuntimeCommunityClient,
    outerBusy:Boolean,onRefresh:()->Unit,onClose:()->Unit){
    val scope=rememberCoroutineScope()
    val latestAccount by rememberUpdatedState(account)
    val latestAccess by rememberUpdatedState(access)
    val latestBusy by rememberUpdatedState(outerBusy)
    val refresh by rememberUpdatedState(onRefresh)
    var week by remember{mutableStateOf<ChallengeWeek?>(null)}
    var busy by remember{mutableStateOf(false)}
    var notice by remember{mutableStateOf("")}
    var change by remember{mutableStateOf<Boolean?>(null)}
    var share by remember{mutableStateOf<LocalDate?>(null)}
    var submitted by remember{mutableStateOf<Set<LocalDate>>(emptySet())}
    val locked=busy||outerBusy
    fun owner()=latestAccess.uid==access.uid&&latestAccess.currentUid()==access.uid&&latestAccount.registered&&
        "workoutChallenge" in latestAccount.features&&!latestBusy
    fun allowed()=owner()&&latestAccount.communityConsent&&latestAccess.healthAllowed()
    LaunchedEffect(account.accountRevision,account.communityConsent,account.challengeConsent,account.features){
        week=null;share=null;submitted=emptySet()
    }
    fun run(action:suspend()->Unit){
        if(busy||!owner())return
        busy=true;notice=""
        scope.launch{
            try{action()}
            catch(e:CancellationException){throw e}
            catch(_:Exception){
                week=null;share=null
                notice="출석 또는 게시물 상태를 확인하지 못했습니다. 서버 정보를 다시 확인해 주세요."
            }finally{busy=false}
        }
    }
    suspend fun load(){
        val value=client.challenges.week(access.uid);check(owner())
        require(!value.consent||allowed())
        week=value
    }
    BackHandler{if(!locked)onClose()}
    Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement=Arrangement.spacedBy(12.dp)){
        Text("주간 출석 챌린지",style=MaterialTheme.typography.headlineMedium)
        Text("월요일부터 일요일까지 한국 시간 기준으로 앱에서 확인된 운동 진행일을 기록합니다.")
        Text("직접 입력한 운동 진행 순서만 확인합니다. 실제 동작이나 운동 효과를 측정·인증하지 않습니다. 목표 횟수를 채우기 위해 무리하지 마세요.")
        Text("참여에 동의한 뒤 운동 시작 화면에서 이번 운동의 출석 반영을 선택하세요. 네트워크가 끊기거나 앱을 다시 열어 이어서 진행한 경우에는 출석을 확인하지 못할 수 있지만 운동 기록은 기기에 유지됩니다.")
        CommunityButton("이번 주 출석 확인","runtime_challenge_load",!locked&&owner()){run{load()}}
        if(locked)LinearProgressIndicator(Modifier.fillMaxWidth())
        if(notice.isNotBlank())Text(notice,modifier=Modifier.testTag("runtime_challenge_notice"))
        val value=week
        if(value!=null){
            Text("참여 동의: "+if(value.consent)"동의" else "미동의",modifier=Modifier.testTag("runtime_challenge_consent_state"))
            CommunityButton(if(value.consent)"참여 동의 철회" else "챌린지 참여 동의","runtime_challenge_consent",
                !locked&&owner()&&(value.consent||allowed())){change=!value.consent}
            if(value.consent&&allowed()){
                val goal=requireNotNull(value.goal)
                Text(value.weekStart.toString()+" ~ "+value.weekStart.plusDays(6),style=MaterialTheme.typography.titleMedium)
                Text("이번 주 출석 "+value.count+" / 목표 "+goal+"일",style=MaterialTheme.typography.titleLarge,
                    modifier=Modifier.testTag("runtime_challenge_count"))
                LinearProgressIndicator(progress={ (value.count.toFloat()/goal).coerceIn(0f,1f) },modifier=Modifier.fillMaxWidth())
                Text("하루 최대 한 번 반영되며 휴식일은 결석으로 계산하지 않습니다. 출석은 순위·결제 혜택과 연결하지 않습니다.")
                value.days.forEachIndexed{i,d->key(d.date){
                    HorizontalDivider()
                    Text(listOf("월","화","수","목","금","토","일")[i]+" · "+d.date+" · "+
                        if(d.credited)"출석 확인" else if(d.date>value.today)"예정일" else "출석 기록 없음",
                        modifier=Modifier.testTag("runtime_challenge_day_$i"))
                    if(d.credited)CommunityButton(if(d.date in submitted)"공개 검토 요청 접수됨" else "운동 요약 공유",
                        "runtime_challenge_share_$i",!locked&&d.date !in submitted){share=d.date}
                }}
            }else Text("건강정보 처리와 커뮤니티 이용 동의가 있어야 참여할 수 있습니다. 참여하지 않아도 운동과 기존 기록은 이용할 수 있습니다.")
        }
        CommunityButton("닫기","runtime_challenge_close",!locked,onClose)
    }
    change?.let{accepted->AlertDialog(onDismissRequest={change=null},
        title={Text(if(accepted)"챌린지 참여 동의" else "참여 동의 철회")},
        text={Text(if(accepted)"선택한 운동의 앱 진행 순서, 계획 식별값, 서버 수신 시각 및 출석일을 저장합니다. 운동 중량·반복 횟수·체중·식단·사진은 전송하지 않습니다. 출석 요약 공개는 별도 확인이 필요합니다."
            else "새 출석 확인을 중단하고 기존 챌린지 출석 표시와 출석 연동 게시물을 공개에서 제외합니다. 다시 동의해도 이전 공개는 자동 복원되지 않습니다. 실제 운동 기록은 유지됩니다. 서버 자료의 완전 삭제는 별도 데이터 삭제 기능이 필요합니다.")},
        confirmButton={TextButton(onClick={
            change=null;val prior=week?:return@TextButton
            if(accepted&&!allowed())return@TextButton
            run{
                client.challenges.consent(access.uid,prior.accountRevision,accepted);check(owner())
                week=null;submitted=emptySet();notice="참여 동의 상태를 저장했습니다. 서버 정보를 새로고침합니다."
                refresh()
            }
        },enabled=!locked,modifier=Modifier.testTag("runtime_challenge_confirm_consent")){Text(if(accepted)"동의" else "철회")}},
        dismissButton={TextButton(onClick={change=null}){Text("취소")}})}
    share?.let{date->AlertDialog(onDismissRequest={share=null},title={Text("운동 요약 공개 확인")},
        text={Text("선택한 출석일 "+date+"의 요약입니다.\n\n"+ATTENDANCE_SUMMARY+
            "\n\n이 문구만 관리자 검토 대상으로 제출합니다. 승인 후 다른 사용자에게 공개됩니다. 실제 운동 날짜, 건강 수치, 사진 및 운동별 중량은 공개하지 않습니다.")},
        confirmButton={TextButton(onClick={
            share=null
            val prior=week?:return@TextButton
            if(!allowed()||!prior.consent||prior.days.none{it.date==date&&it.credited})return@TextButton
            run{
                check(allowed())
                val result=client.submitSummary(access.uid,recordDigest("fp-attendance-share-v1|"+date),date)
                check(allowed());submitted=submitted+date
                notice=if(result.replay)"기존 요약 게시물 상태를 확인했습니다. 내 게시물에서 관리하세요." else "운동 요약 공개 검토 요청을 접수했습니다. 승인 전에는 공개되지 않습니다."
            }
        },enabled=!locked,modifier=Modifier.testTag("runtime_challenge_confirm_share")){Text("검토 요청 제출")}},
        dismissButton={TextButton(onClick={share=null}){Text("취소")}})}
}
