package com.haebi.fitpartner.community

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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.TemporalAdjusters
import java.util.UUID

private fun JSONArray.objects()=(0 until length()).map{getJSONObject(it)}
private fun obj(vararg values:Pair<String,Any>)=JSONObject().apply{values.forEach{(k,v)->put(k,v)}}
@Composable fun AuthenticatedCommunityEntry(tokenProvider:suspend ()->String?){
    val api=remember{DemoCommunityClient(tokenProvider)}
    var open by remember{mutableStateOf(false)}
    OutlinedButton(onClick={open=true},modifier=Modifier.fillMaxWidth().heightIn(min=48.dp).testTag("community_authenticated_open")){Text("커뮤니티 연결 테스트")}
    if(open)Dialog(onDismissRequest={},properties=DialogProperties(dismissOnBackPress=false,dismissOnClickOutside=false,usePlatformDefaultWidth=false)){
        Surface(Modifier.fillMaxSize()){CommunityContent(api,onClose={open=false})}
    }
}
@Composable internal fun CommunityContent(api:CommunityApi,onClose:()->Unit){
    val scope=rememberCoroutineScope()
    var consent by remember{mutableStateOf(false)}
    var enrolled by remember{mutableStateOf(false)}
    var publishConsent by remember{mutableStateOf(false)}
    var busy by remember{mutableStateOf(false)}
    var status by remember{mutableStateOf("")}
    var feed by remember{mutableStateOf<List<JSONObject>>(emptyList())}
    var own by remember{mutableStateOf<List<JSONObject>>(emptyList())}
    var blocked by remember{mutableStateOf<List<JSONObject>>(emptyList())}
    var attendance by remember{mutableStateOf<Int?>(null)}
    var pendingAction by remember{mutableStateOf<Pair<String,JSONObject>?>(null)}
    var publishKey by remember{mutableStateOf("fixture-post-"+UUID.randomUUID().toString())}
    var next by remember{mutableStateOf<Long?>(null)}
    val monday=remember{LocalDate.now(ZoneId.of("Asia/Seoul")).with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))}
    suspend fun reload(){
        val page=api.call("feed",obj("after" to JSONObject.NULL,"limit" to 20)) as JSONObject
        feed=page.getJSONArray("items").objects();next=if(page.isNull("next"))null else page.getLong("next")
        own=(api.call("own") as JSONArray).objects()
        blocked=(api.call("blocked") as JSONArray).objects()
        attendance=(api.call("attendance",obj("start" to monday.toString())) as JSONObject).getInt("count")
    }
    fun run(action:suspend ()->Unit){
        if(busy)return
        busy=true;status=""
        scope.launch{
            try{action()}catch(e:CancellationException){throw e}catch(_:Exception){
                status="개발 서버 연결, 권한 또는 최신 게시물 상태를 확인해 주세요."
            }finally{busy=false}
        }
    }
    Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement=Arrangement.spacedBy(12.dp)){
        Text("커뮤니티",style=MaterialTheme.typography.headlineMedium)
        Text("개발용 인증 계정과 로컬 서버의 합성 게시물만 사용합니다. 실제 건강 기록·사진·연락처는 게시할 수 없습니다.")
        if(busy)LinearProgressIndicator(Modifier.fillMaxWidth())
        if(status.isNotBlank())Text(status,modifier=Modifier.testTag("community_status"))
        if(!enrolled){
            Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                Checkbox(consent,{consent=it},enabled=!busy,modifier=Modifier.testTag("community_consent"))
                Text("성인 및 개발용 커뮤니티 이용 조건 확인")
            }
            Button(onClick={run{api.call("enroll",obj("adult" to true,"termsAccepted" to true,"version" to "v1"));reload();enrolled=true}},
                enabled=consent&&!busy,modifier=Modifier.fillMaxWidth().heightIn(min=48.dp).testTag("community_enroll")){Text("이용 동의 및 연결")}
        }else{
            OutlinedButton(onClick={run{reload()}},enabled=!busy,modifier=Modifier.fillMaxWidth()){Text("새로고침")}
            Text("주간 출석 ${attendance?.toString()?:"미확인"}일",style=MaterialTheme.typography.titleMedium)
            Text("서버에서 확인한 완료 기록만 집계합니다. 실제 운동 기록 연동 전입니다.")
            HorizontalDivider()
            Text("테스트 게시물 작성",style=MaterialTheme.typography.titleLarge)
            Text("테스트 게시물 운동완료")
            Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                Checkbox(publishConsent,{publishConsent=it},enabled=!busy,modifier=Modifier.testTag("community_public_consent"))
                Text("테스트 게시물 공개에 동의 (검토 전 미노출)")
            }
            Button(onClick={run{
                api.call("submit",obj("key" to publishKey,"text" to "테스트 게시물 운동완료","publicConsent" to true))
                publishKey="fixture-post-"+UUID.randomUUID().toString();publishConsent=false;reload()
                status="검토 대기 게시물로 등록했습니다."
            }},enabled=publishConsent&&!busy,modifier=Modifier.fillMaxWidth().heightIn(min=48.dp).testTag("community_submit")){Text("검토 요청")}
            Text("내 게시물",style=MaterialTheme.typography.titleLarge)
            if(own.isEmpty())Text("등록한 게시물이 없습니다.")
            own.forEach{p->
                val id=p.getString("id")
                Text(p.getString("text")+" · "+when(p.getString("state")){"pending_review"->"검토 대기";"published"->"공개";"reported"->"신고 검토";else->"숨김"})
                TextButton(onClick={pendingAction="withdraw" to obj("postId" to id,"revision" to p.getLong("revision"))},enabled=!busy){Text("게시 철회")}
            }
            HorizontalDivider()
            Text("공개 피드",style=MaterialTheme.typography.titleLarge)
            if(feed.isEmpty())Text("볼 수 있는 승인 게시물이 없습니다.",modifier=Modifier.testTag("community_empty"))
            feed.forEach{p->
                val id=p.getString("id")
                Text(p.getString("authorAlias"),style=MaterialTheme.typography.labelLarge)
                Text(p.getString("text"))
                Row(horizontalArrangement=Arrangement.spacedBy(6.dp)){
                    OutlinedButton(onClick={run{api.call("react",obj("postId" to id,"value" to !p.getBoolean("reacted")));reload()}},enabled=!busy){Text("응원 ${p.getInt("reactionCount")}")}
                    TextButton(onClick={pendingAction="report" to obj("postId" to id,"reason" to "other")},enabled=!busy){Text("신고")}
                    TextButton(onClick={pendingAction="block" to obj("postId" to id)},enabled=!busy){Text("차단")}
                }
                HorizontalDivider()
            }
            next?.let{cursor->OutlinedButton(onClick={run{
                val page=api.call("feed",obj("after" to cursor,"limit" to 20)) as JSONObject
                feed=(feed+page.getJSONArray("items").objects()).distinctBy{it.getString("id")}
                next=if(page.isNull("next"))null else page.getLong("next")
            }},enabled=!busy,modifier=Modifier.fillMaxWidth()){Text("더 보기")}}
            Text("차단 관리",style=MaterialTheme.typography.titleLarge)
            if(blocked.isEmpty())Text("차단한 계정이 없습니다.")
            blocked.forEach{b->
                Text(b.getString("alias"))
                OutlinedButton(onClick={run{api.call("unblock",obj("key" to b.getString("key")));reload()}},enabled=!busy){Text("차단 해제")}
            }
        }
        OutlinedButton(onClick=onClose,enabled=!busy,modifier=Modifier.fillMaxWidth().heightIn(min=48.dp)){Text("닫기")}
    }
    pendingAction?.let{(action,body)->
        val title=when(action){"report"->"게시물 신고";"block"->"계정 차단";else->"게시 철회"}
        AlertDialog(onDismissRequest={pendingAction=null},title={Text(title)},text={Text("합성 커뮤니티의 선택한 항목에만 적용합니다.")},
            confirmButton={TextButton(onClick={pendingAction=null;run{api.call(action,body);reload();status="요청을 처리했습니다."}}){Text("확인")}},
            dismissButton={TextButton(onClick={pendingAction=null}){Text("취소")}})
    }
}
