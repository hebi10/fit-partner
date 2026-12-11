package com.haebi.fitpartner.community

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import com.haebi.fitpartner.photos.*
import com.haebi.fitpartner.records.RuntimeRecordAccess
import com.haebi.fitpartner.runtime.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.LocalDate

internal fun canReadCommunity(a:RuntimeAccountStatus)=a.registered&&a.communityConsent&&"mediaPublication" in a.features
internal fun publicationLabel(state:PublicationState)=when(state){
    PublicationState.PENDING->"검토 대기"
    PublicationState.PUBLISHED->"공개 승인"
    PublicationState.REPORTED->"신고 접수 · 비공개"
    PublicationState.HIDDEN->"관리자 숨김"
    PublicationState.WITHDRAWN->"공개 철회"
}
internal fun publicationDate(at:Long)=DateTimeFormatter.ofPattern("yyyy.MM.dd HH:mm")
    .withZone(ZoneId.of("Asia/Seoul")).format(Instant.ofEpochMilli(at))
internal enum class CommunitySection(val label:String){FEED("피드"),COMPOSE("글 작성"),MINE("내 게시물"),BLOCKS("차단 관리")}
private data class PendingConsent(val revision:Long,val accepted:Boolean)

@Composable internal fun CommunityButton(label:String,tag:String,enabled:Boolean,onClick:()->Unit){
    OutlinedButton(onClick=onClick,enabled=enabled,modifier=Modifier.fillMaxWidth().heightIn(min=48.dp).testTag(tag)){Text(label)}
}
@Composable internal fun RuntimeCommunityControls(account:RuntimeAccountStatus,access:RuntimeRecordAccess,
    client:RuntimeCommunityClient,photos:RuntimePhotoClient?,outerBusy:Boolean,onRefresh:()->Unit){
    var open by remember{mutableStateOf(false)}
    if("mediaPublication" !in account.features){
        Text("커뮤니티는 아직 활성화되지 않았습니다.",modifier=Modifier.testTag("runtime_community_disabled"));return
    }
    CommunityButton("운동 커뮤니티","runtime_community_open",!outerBusy){open=true}
    if(open)Dialog(onDismissRequest={},properties=DialogProperties(usePlatformDefaultWidth=false,dismissOnBackPress=false,
        dismissOnClickOutside=false,securePolicy=SecureFlagPolicy.SecureOn)){
        Surface(Modifier.fillMaxSize()){
            RuntimeCommunityContent(account,access,client,photos,outerBusy,onRefresh){open=false}
        }
    }
}

@Composable internal fun RuntimeCommunityContent(account:RuntimeAccountStatus,access:RuntimeRecordAccess,client:RuntimeCommunityClient,
    photos:RuntimePhotoClient?,outerBusy:Boolean,onRefresh:()->Unit,onClose:()->Unit){
    val scope=rememberCoroutineScope()
    val focus=LocalFocusManager.current
    val keyboard=LocalSoftwareKeyboardController.current
    val currentAccount by rememberUpdatedState(account)
    val currentAccess by rememberUpdatedState(access)
    val currentBusy by rememberUpdatedState(outerBusy)
    val refresh by rememberUpdatedState(onRefresh)
    var section by remember{mutableStateOf(CommunitySection.FEED)}
    var feed by remember{mutableStateOf<CommunityPage<CommunityPost>?>(null)}
    var mine by remember{mutableStateOf<CommunityPage<MyPublication>?>(null)}
    var viewed by remember{mutableStateOf<PublicationImage?>(null)}
    var choices by remember{mutableStateOf<List<RemotePhoto>>(emptyList())}
    var attached by remember{mutableStateOf<RemotePhoto?>(null)}
    var attachmentPreview by remember{mutableStateOf<android.graphics.Bitmap?>(null)}
    var caption by remember{mutableStateOf("")}
    var publicConsent by remember{mutableStateOf(false)}
    var busy by remember{mutableStateOf(false)}
    var notice by remember{mutableStateOf("")}
    var pendingConsent by remember{mutableStateOf<PendingConsent?>(null)}
    var changeConsent by remember{mutableStateOf<Boolean?>(null)}
    var withdraw by remember{mutableStateOf<MyPublication?>(null)}
    var reporting by remember{mutableStateOf<CommunityPost?>(null)}
    var reason by remember{mutableStateOf<ReportReason?>(null)}
    var blocking by remember{mutableStateOf<CommunityPost?>(null)}
    var blockedPage by remember{mutableStateOf<BlockedPage?>(null)}
    var unblocking by remember{mutableStateOf<BlockedAuthor?>(null)}
    val locked=busy||outerBusy
    fun owner()=currentAccess.uid==access.uid&&currentAccess.currentUid()==access.uid&&currentAccount.registered&&
        "mediaPublication" in currentAccount.features&&!currentBusy
    fun readable()=owner()&&canReadCommunity(currentAccount)&&pendingConsent==null
    fun attachable()=readable()&&photos!=null&&photoReadAllowed(currentAccount)&&currentAccess.healthAllowed()
    fun clearVisible(){feed=null;viewed=null;choices=emptyList();attached=null;attachmentPreview=null;caption="";publicConsent=false;reporting=null;blocking=null}
    LaunchedEffect(account.accountRevision,account.communityConsent,account.photoConsent,account.features){
        clearVisible();mine=null;blockedPage=null;unblocking=null
        val pending=pendingConsent
        if(pending!=null&&account.accountRevision>=pending.revision&&account.communityConsent==pending.accepted)pendingConsent=null
        if(!canReadCommunity(account)&&section!=CommunitySection.BLOCKS)section=CommunitySection.MINE
    }
    fun run(action:suspend()->Unit){
        if(busy||!owner())return
        busy=true;notice="";focus.clearFocus();keyboard?.hide()
        scope.launch{
            try{action()}
            catch(e:CancellationException){throw e}
            catch(_:Exception){viewed=null;notice="요청 결과 또는 최신 게시물 상태를 확인하지 못했습니다. 목록을 다시 조회해 주세요."}
            finally{busy=false}
        }
    }
    suspend fun loadFeed(cursor:PublicationCursor?=null){
        check(readable());viewed=null
        val page=client.feed(access.uid,cursor);check(readable());feed=page
    }
    suspend fun loadMine(cursor:PublicationCursor?=null){
        check(owner());val page=client.mine(access.uid,cursor);check(owner());mine=page
    }
    suspend fun loadBlocks(cursor:String?=null){
        check(owner());val page=client.blocked(access.uid,cursor);check(owner());blockedPage=page
    }
    BackHandler{if(!locked)onClose()}
    Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).imePadding()
        .verticalScroll(rememberScrollState()).padding(20.dp),verticalArrangement=Arrangement.spacedBy(12.dp)){
        Text("운동 커뮤니티",style=MaterialTheme.typography.headlineMedium)
        Text("운동 경험을 공유하고 서로 응원할 수 있습니다. 개인정보, 다른 사람의 사진, 위험한 운동·감량 조언을 게시하지 마세요.")
        Text("새 게시물은 관리자 검토 후 승인된 경우에만 공개됩니다. 비공개 사진과 건강 기록은 자동 공개되지 않습니다.")
        if(pendingConsent!=null){
            Text("변경된 이용 동의를 서버에서 확인해야 합니다.")
            CommunityButton("동의 상태 새로고침","runtime_community_consent_refresh",!locked,refresh)
        }else CommunityButton(if(account.communityConsent)"커뮤니티 이용 동의 철회" else "커뮤니티 이용 동의",
            "runtime_community_consent",!locked&&owner()){changeConsent=!account.communityConsent}
        if(locked)LinearProgressIndicator(Modifier.fillMaxWidth())
        if(notice.isNotBlank())Text(notice,modifier=Modifier.testTag("runtime_community_notice"))
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(4.dp)){
            CommunitySection.entries.filter{it!=CommunitySection.BLOCKS}.forEach{s->
                FilterChip(selected=section==s,onClick={section=s;viewed=null;notice=""},enabled=!locked&&(s==CommunitySection.MINE||readable()),
                    label={Text(s.label)},modifier=Modifier.testTag("runtime_community_section_"+s.name.lowercase()))
            }
        }
        CommunityButton("차단 사용자 관리","runtime_community_section_blocks",!locked&&owner()){
            section=CommunitySection.BLOCKS;viewed=null;notice="";feed=null;blockedPage=null
        }
        when(section){
            CommunitySection.BLOCKS->{
                Text("차단 사용자 관리",style=MaterialTheme.typography.titleLarge)
                Text("본인이 차단한 작성자만 표시합니다. 계정 이름 대신 차단 관리용 식별번호와 차단 시각을 사용합니다.")
                Text("상대방도 나를 차단한 경우에는 내 차단을 해제해도 서로의 게시물이 표시되지 않습니다.")
                CommunityButton("차단 목록 확인","runtime_community_blocked_list",!locked&&owner()){run{
                    blockedPage=null;loadBlocks()
                }}
                blockedPage?.let{page->
                    if(page.items.isEmpty())Text(if(page.cursor==null)"현재 페이지에 차단한 작성자가 없습니다." else "이 페이지에는 활성 차단이 없습니다. 다음 목록을 확인하세요.")
                    page.items.forEach{entry->key(entry.id){
                        HorizontalDivider()
                        Text(entry.label,style=MaterialTheme.typography.titleMedium)
                        Text("차단 시각: "+publicationDate(entry.at))
                        CommunityButton("차단 해제","runtime_community_unblock_"+entry.id,!locked&&owner()){unblocking=entry}
                    }}
                    page.cursor?.let{cursor->CommunityButton("차단 목록 다음 페이지","runtime_community_blocks_next",!locked&&owner()){run{loadBlocks(cursor)}}}
                }
            }
            CommunitySection.FEED->if(readable()){
                CommunityButton("최신 피드 조회","runtime_community_feed",!locked){run{feed=null;loadFeed()}}
                val page=feed
                if(page!=null){
                    if(page.items.isEmpty())Text("현재 페이지에 표시할 승인 게시물이 없습니다.")
                    page.items.forEach{post->key(post.id){
                        HorizontalDivider()
                        Text((if(post.mine)"내 게시물 · " else "")+publicationDate(post.createdAt),style=MaterialTheme.typography.labelLarge)
                        if(post.attendanceSummary)Text("출석 연동 · 사용자 입력 기반",style=MaterialTheme.typography.labelLarge)
                        if(post.caption.isNotBlank())Text(post.caption)
                        Text("응원 "+post.cheers+"개",modifier=Modifier.testTag("runtime_community_cheers_"+post.id))
                        if(post.hasImage)CommunityButton("게시물 사진 보기","runtime_community_read_"+post.id,!locked){run{
                            check(readable());val result=client.read(access.uid,post);check(readable());viewed=result
                        }}
                        if(!post.mine){
                            CommunityButton(if(post.cheered)"응원 취소" else "응원하기","runtime_community_react_"+post.id,!locked){run{
                                check(readable())
                                val result=client.react(access.uid,post.id,!post.cheered)
                                check(readable())
                                feed=feed?.let{it.copy(items=it.items.map{p->if(p.id==post.id)p.copy(cheers=result.count,cheered=result.active)else p})}
                            }}
                            Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                                TextButton(onClick={reporting=post;reason=null},enabled=!locked,modifier=Modifier.testTag("runtime_community_report_"+post.id)){Text("신고")}
                                TextButton(onClick={blocking=post},enabled=!locked,modifier=Modifier.testTag("runtime_community_block_"+post.id)){Text("작성자 차단")}
                            }
                        }
                    }}
                    page.cursor?.let{next->CommunityButton("다음 게시물","runtime_community_feed_next",!locked){run{loadFeed(next)}}}
                }
                viewed?.let{v->
                    HorizontalDivider();Text("선택한 게시물 사진",style=MaterialTheme.typography.titleMedium)
                    v.bitmap?.let{b->Image(b.asImageBitmap(),contentDescription="승인된 게시물 사진",modifier=Modifier.fillMaxWidth().heightIn(max=320.dp),contentScale=ContentScale.Fit)}
                    CommunityButton("사진 닫기","runtime_community_close_image",!locked){viewed=null}
                }
            }else Text("커뮤니티 이용 동의 후 승인된 피드를 확인할 수 있습니다.")
            CommunitySection.COMPOSE->if(readable()){
                Text("게시물 작성",style=MaterialTheme.typography.titleLarge)
                OutlinedTextField(caption,{caption=it.take(300);publicConsent=false},enabled=!locked,label={Text("공유할 글 (최대 300자)")},
                    keyboardOptions=KeyboardOptions(imeAction=ImeAction.Done),keyboardActions=KeyboardActions(onDone={focus.clearFocus();keyboard?.hide()}),
                    modifier=Modifier.fillMaxWidth().heightIn(min=96.dp).testTag("runtime_community_caption"))
                Text(caption.length.toString()+"/300")
                if(attachable()){
                    CommunityButton("비공개 변화 사진 선택","runtime_community_photos",!locked){run{
                        val result=requireNotNull(photos).list(access.uid);check(attachable())
                        choices=result.filter{it.state=="ready"&&it.purpose==PhotoPurpose.PROGRESS}
                        attached=null;attachmentPreview=null;publicConsent=false
                    }}
                    choices.forEach{p->key(p.id){
                        Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                            RadioButton(selected=attached?.id==p.id,onClick={
                                attached=null;attachmentPreview=null;publicConsent=false
                                run{
                                    check(attachable());val preview=requireNotNull(photos).read(access.uid,p);check(attachable())
                                    attached=p;attachmentPreview=preview
                                }
                            },
                                enabled=!locked,modifier=Modifier.testTag("runtime_community_attach_"+p.id))
                            Column{Text(p.date.toString()+" · 변화 사진");if(p.memo.isNotBlank())Text(p.memo)}
                        }
                    }}
                    if(attached!=null){
                        attachmentPreview?.let{b->Image(b.asImageBitmap(),contentDescription="공개 대상으로 선택한 비공개 변화 사진",
                            modifier=Modifier.fillMaxWidth().heightIn(max=280.dp),contentScale=ContentScale.Fit)}
                        CommunityButton("사진 첨부 해제","runtime_community_remove_attachment",!locked){attached=null;attachmentPreview=null;publicConsent=false}
                    }
                }else Text("사진을 첨부하려면 비공개 사진 저장 동의와 건강정보 처리 동의가 필요합니다. 글만 제출할 수 있습니다.")
                if(attached!=null)Text("선택한 변화 사진만 공개 대상으로 제출합니다. 사진의 비공개 메모는 공개되지 않습니다.")
                Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                    Checkbox(publicConsent,{focus.clearFocus();keyboard?.hide();publicConsent=it},enabled=!locked,modifier=Modifier.testTag("runtime_community_public_consent"))
                    Text("선택한 글과 첨부 사진이 검토를 거쳐 다른 이용자에게 공개될 수 있음을 확인했습니다.")
                }
                CommunityButton("검토 요청 제출","runtime_community_submit",!locked&&publicConsent&&validCaption(caption.trim(),attached!=null)&&
                    (attached==null||attachable()&&attachmentPreview!=null)){
                    if(!readable()||!publicConsent||attached!=null&&(!attachable()||attachmentPreview==null))return@CommunityButton
                    val text=caption.trim();val photo=attached
                    if(!validCaption(text,photo!=null))return@CommunityButton
                    run{
                        val key=aiIntentKey("community-post-v1",currentAccount.accountRevision,
                            LocalDate.now(ZoneId.of("UTC")).toString(),text,photo?.id.orEmpty(),photo?.revision?:0L)
                        val result=client.submit(access.uid,key,text,photo)
                        check(readable());caption="";attached=null;attachmentPreview=null;choices=emptyList();publicConsent=false
                        section=CommunitySection.MINE;mine=null;loadMine()
                        notice=if(result.replay)"기존 제출 상태를 확인했습니다." else "검토 요청이 접수되었습니다. 승인 전에는 공개되지 않습니다."
                    }
                }
                Text("동일한 날짜·내용의 제출은 중복 요청으로 처리됩니다. 제출 상태가 불명확하면 내 게시물에서 먼저 확인하세요.",style=MaterialTheme.typography.bodySmall)
            }else Text("커뮤니티 이용 동의 후 글을 작성할 수 있습니다.")
            CommunitySection.MINE->{
                CommunityButton("내 게시물 조회","runtime_community_mine",!locked&&owner()){run{mine=null;loadMine()}}
                mine?.let{page->
                    if(page.items.isEmpty())Text("현재 페이지에 내 게시물이 없습니다.")
                    page.items.forEach{post->key(post.id){
                        HorizontalDivider();Text(publicationLabel(post.state),style=MaterialTheme.typography.titleMedium)
                        Text(publicationDate(post.createdAt))
                        if(readable()&&post.sourceReady&&post.attendanceSummary)Text("출석 연동 · 사용자 입력 기반")
                        if(readable()&&post.sourceReady&&post.caption.isNotBlank())Text(post.caption)
                        if(!post.sourceReady&&post.state!=PublicationState.WITHDRAWN)Text("동의 또는 원본 사진 상태가 변경되어 공개 내용을 볼 수 없습니다.")
                        if(post.state!=PublicationState.WITHDRAWN)
                            CommunityButton("게시물 공개 철회","runtime_community_withdraw_"+post.id,!locked&&owner()){withdraw=post}
                    }}
                    page.cursor?.let{next->CommunityButton("내 게시물 다음 페이지","runtime_community_mine_next",!locked&&owner()){run{loadMine(next)}}}
                }
            }
        }
        CommunityButton("닫기","runtime_community_close",!locked,onClose)
    }
    changeConsent?.let{accepted->AlertDialog(onDismissRequest={changeConsent=null},
        title={Text(if(accepted)"커뮤니티 이용 동의" else "커뮤니티 이용 동의 철회")},
        text={Text(if(accepted)"게시물 검토·신고·차단 정책에 따라 이용합니다. 글과 사진 공개는 게시물마다 별도 동의해야 합니다."
            else "피드 접근과 새 게시물 공개를 중단합니다. 이전에 승인된 게시물도 공개에서 제외되며 재동의만으로 복원되지 않습니다. 내 게시물에서 철회할 수 있습니다.")},
        confirmButton={TextButton(onClick={
            changeConsent=null;clearVisible();mine=null
            run{
                val result=client.consent(access.uid,currentAccount.accountRevision,accepted)
                pendingConsent=PendingConsent(result.revision,result.accepted);section=CommunitySection.MINE
                notice="동의 변경을 저장했습니다. 서버 정보를 새로고침합니다.";refresh()
            }
        },enabled=!locked,modifier=Modifier.testTag("runtime_community_confirm_consent")){Text(if(accepted)"동의" else "철회")}},
        dismissButton={TextButton(onClick={changeConsent=null}){Text("취소")}})}
    withdraw?.let{post->AlertDialog(onDismissRequest={withdraw=null},title={Text("게시물 공개 철회")},
        text={Text("게시물을 공개에서 철회합니다. 비공개 원본 사진과 운동 기록은 삭제하지 않습니다.")},
        confirmButton={TextButton(onClick={withdraw=null;run{
            client.withdraw(access.uid,post);mine=null;loadMine();feed=null;viewed=null;notice="게시물 공개 철회를 확인했습니다."
        }},enabled=!locked,modifier=Modifier.testTag("runtime_community_confirm_withdraw")){Text("철회")}},
        dismissButton={TextButton(onClick={withdraw=null}){Text("취소")}})}
    reporting?.let{post->AlertDialog(onDismissRequest={reporting=null},title={Text("게시물 신고")},text={
        Column{ReportReason.entries.forEach{r->
            Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                RadioButton(selected=reason==r,onClick={reason=r},enabled=!locked,modifier=Modifier.testTag("runtime_community_reason_"+r.wire))
                Text(r.label)
            }
        }}
    },confirmButton={TextButton(onClick={
        val selected=reason?:return@TextButton;reporting=null;reason=null
        run{check(readable());client.report(access.uid,post.id,selected);feed=null;viewed=null;loadFeed();notice="신고를 접수했습니다. 게시물은 검토 대상으로 전환됩니다."}
    },enabled=!locked&&reason!=null,modifier=Modifier.testTag("runtime_community_confirm_report")){Text("신고 접수")}},
        dismissButton={TextButton(onClick={reporting=null;reason=null}){Text("취소")}})}
    blocking?.let{post->AlertDialog(onDismissRequest={blocking=null},title={Text("작성자 차단")},
        text={Text("이 작성자와 서로의 게시물이 표시되지 않도록 차단합니다. 차단 사용자 관리에서 나중에 해제할 수 있습니다.")},
        confirmButton={TextButton(onClick={blocking=null;run{
            check(readable());val entry=client.block(access.uid,post.id);feed=null;viewed=null;blockedPage=null
            notice=if(entry==null)"작성자 차단을 확인했습니다." else entry.label+" 차단을 확인했습니다. 차단 사용자 관리에서 확인하세요."
            // Never leave a pre-block feed visible after a successful write.
        }},enabled=!locked,modifier=Modifier.testTag("runtime_community_confirm_block")){Text("차단")}},
        dismissButton={TextButton(onClick={blocking=null}){Text("취소")}})}
    unblocking?.let{entry->AlertDialog(onDismissRequest={unblocking=null},title={Text("작성자 차단 해제")},
        text={Text(entry.label+"에 대한 내 차단을 해제합니다. 상대방의 차단, 신고·숨김, 공개 동의 철회 상태에는 영향을 주지 않습니다.")},
        confirmButton={TextButton(onClick={unblocking=null;run{
            check(owner());client.unblock(access.uid,entry);check(owner())
            blockedPage=null;feed=null;viewed=null
            loadBlocks();notice="내 차단 해제를 확인했습니다."
        }},enabled=!locked,modifier=Modifier.testTag("runtime_community_confirm_unblock")){Text("해제")}},
        dismissButton={TextButton(onClick={unblocking=null}){Text("취소")}})}
}
