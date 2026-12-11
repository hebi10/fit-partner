package com.haebi.fitpartner.community

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import com.haebi.fitpartner.records.RuntimeRecordAccess
import com.haebi.fitpartner.runtime.RuntimeAccountStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable internal fun RuntimeModerationControls(account:RuntimeAccountStatus,access:RuntimeRecordAccess,
    client:RuntimeCommunityClient,outerBusy:Boolean){
    val scope=rememberCoroutineScope()
    val latestAccess by rememberUpdatedState(access)
    val latestAccount by rememberUpdatedState(account)
    var allowed by remember{mutableStateOf(false)}
    var checking by remember{mutableStateOf(false)}
    var open by remember{mutableStateOf(false)}
    var notice by remember{mutableStateOf("")}
    fun same()=latestAccess.currentUid()==access.uid&&latestAccess.uid==access.uid&&latestAccount.registered&&"mediaPublication" in latestAccount.features
    LaunchedEffect(account.accountRevision,account.features){allowed=false;open=false;notice=""}
    // Role is fetched from the authenticated server, never assigned by client settings.
    CommunityButton("게시물 검토 권한 확인","runtime_moderation_role",!outerBusy&&!checking&&same()){
        if(checking||!same())return@CommunityButton
        checking=true;allowed=false;notice=""
        scope.launch{
            try{val value=client.role(access.uid);if(same()){allowed=value;notice=if(value)"검토 권한을 확인했습니다." else "관리자 검토 권한이 없습니다."}}
            catch(e:CancellationException){throw e}
            catch(_:Exception){notice="검토 권한을 확인할 수 없습니다."}
            finally{checking=false}
        }
    }
    if(notice.isNotBlank())Text(notice,modifier=Modifier.testTag("runtime_moderation_role_notice"))
    if(allowed)CommunityButton("관리자 게시물 검토","runtime_moderation_open",!outerBusy&&!checking&&same()){open=true}
    if(open&&allowed&&same())Dialog(onDismissRequest={},properties=DialogProperties(usePlatformDefaultWidth=false,dismissOnBackPress=false,
        dismissOnClickOutside=false,securePolicy=SecureFlagPolicy.SecureOn)){
        Surface(Modifier.fillMaxSize()){
            RuntimeModerationContent(access,client,outerBusy,onClose={open=false},onDenied={open=false;allowed=false;notice="검토 권한을 다시 확인해 주세요."})
        }
    }
}

@Composable internal fun RuntimeModerationContent(access:RuntimeRecordAccess,client:RuntimeCommunityClient,outerBusy:Boolean,
    onClose:()->Unit,onDenied:()->Unit){
    val scope=rememberCoroutineScope()
    val latestAccess by rememberUpdatedState(access)
    val latestBusy by rememberUpdatedState(outerBusy)
    var busy by remember{mutableStateOf(false)}
    var queue by remember{mutableStateOf<CommunityPage<ReviewItem>?>(null)}
    var selected by remember{mutableStateOf<ReviewItem?>(null)}
    var content by remember{mutableStateOf<ReviewContent?>(null)}
    var decision by remember{mutableStateOf<Boolean?>(null)}
    var notice by remember{mutableStateOf("")}
    val locked=busy||outerBusy
    fun same()=latestAccess.uid==access.uid&&latestAccess.currentUid()==access.uid&&!latestBusy
    fun run(action:suspend()->Unit){
        if(busy||!same())return
        busy=true;notice=""
        scope.launch{
            try{
                val allowed=client.role(access.uid)
                if(!same()||!allowed){queue=null;content=null;selected=null;onDenied();return@launch}
                action()
                check(same())
            }catch(e:CancellationException){throw e}
            catch(_:Exception){content=null;notice="검토 권한 또는 최신 게시물 상태를 확인하지 못했습니다. 대기 목록을 다시 확인해 주세요."}
            finally{busy=false}
        }
    }
    suspend fun load(cursor:PublicationCursor?=null){
        selected=null;content=null
        val result=client.queue(access.uid,cursor);check(same());queue=result
    }
    BackHandler{if(!locked)onClose()}
    Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement=Arrangement.spacedBy(12.dp)){
        Text("관리자 게시물 검토",style=MaterialTheme.typography.headlineMedium)
        Text("서버가 확인한 검토 권한으로만 사용합니다. 게시물에 포함된 개인정보, 타인의 사진, 괴롭힘·위험한 조언 및 스팸을 확인하세요. 자기 게시물은 승인할 수 없습니다.")
        CommunityButton("검토 대기 목록","runtime_moderation_queue",!locked&&same()){run{queue=null;load()}}
        if(locked)LinearProgressIndicator(Modifier.fillMaxWidth())
        if(notice.isNotBlank())Text(notice,modifier=Modifier.testTag("runtime_moderation_notice"))
        queue?.let{page->
            if(page.items.isEmpty())Text("현재 페이지에 검토할 게시물이 없습니다.")
            page.items.forEach{item->key(item.id){
                HorizontalDivider()
                Text(publicationLabel(item.state)+" · "+publicationDate(item.createdAt))
                CommunityButton("내용 검토","runtime_moderation_read_"+item.id,!locked){run{
                    selected=item;content=null
                    val result=client.reviewRead(access.uid,item);check(same());content=result
                }}
            }}
            page.cursor?.let{next->CommunityButton("다음 대기 목록","runtime_moderation_next",!locked){run{load(next)}}}
        }
        selected?.let{item->
            HorizontalDivider()
            Text("선택 게시물 검토",style=MaterialTheme.typography.titleLarge)
            val data=content?.takeIf{it.id==item.id&&it.revision==item.revision}
            if(data!=null){
                if(data.attendanceSummary)Text("출석 연동 · 사용자 입력 기반",style=MaterialTheme.typography.labelLarge)
                if(data.caption.isNotBlank())Text(data.caption)
                Text("신고 사유: "+data.reasons.joinToString(", "){it.label}.ifBlank{"없음"})
                data.image?.let{b->Image(b.asImageBitmap(),contentDescription="관리자 검토용 사진",modifier=Modifier.fillMaxWidth().heightIn(max=360.dp),contentScale=ContentScale.Fit)}
                CommunityButton("공개 승인","runtime_moderation_approve",!locked&&same()){decision=true}
            }else Text("내용을 확인하지 못한 게시물은 승인할 수 없습니다.")
            CommunityButton("숨김 처리","runtime_moderation_hide",!locked&&same()){decision=false}
        }
        CommunityButton("닫기","runtime_moderation_close",!locked,onClose)
    }
    decision?.let{approve->AlertDialog(onDismissRequest={decision=null},
        title={Text(if(approve)"공개 승인 확인" else "숨김 처리 확인")},
        text={Text(if(approve)"정책 위반이 없음을 검토했으며 공개를 승인합니다." else "이 게시물은 공개에서 제외됩니다.")},
        confirmButton={TextButton(onClick={
            decision=null;val item=selected?:return@TextButton
            if(approve&&(content?.id!=item.id||content?.revision!=item.revision))return@TextButton
            run{client.review(access.uid,item,approve);load();notice=if(approve)"공개 승인 결과를 저장했습니다." else "숨김 처리 결과를 저장했습니다."}
        },enabled=!locked,modifier=Modifier.testTag("runtime_moderation_confirm")){Text("확인")}},
        dismissButton={TextButton(onClick={decision=null}){Text("취소")}})}
}
