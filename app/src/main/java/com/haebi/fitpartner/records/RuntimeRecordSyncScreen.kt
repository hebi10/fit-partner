package com.haebi.fitpartner.records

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
import androidx.compose.ui.window.SecureFlagPolicy
import com.haebi.fitpartner.runtime.RuntimeAccountStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

private fun kindLabel(kind:String)=when(kind){
    "checkin"->"신체 기록";"meal"->"식단";"workout"->"수동 운동";"session"->"완료·종료 세션"
    "report-selection"->"AI 보고서 항목";else->"저장 보고서"
}
private fun syncDescription(entry:SyncEntry):String{
    val raw=entry.value?:return "삭제 또는 기록 없음"
    val v=JSONObject(raw)
    fun show(k:String)=if(v.isNull(k))"미기록" else v.get(k).toString()
    return when(entry.key.kind){
        "checkin"->v.getString("date")+" · 체중 "+show("weight")+" g · 수면 "+show("sleep")+"분 · 물 "+show("water")+" ml · 컨디션 "+show("condition")
        "meal"->v.getString("date")+" · "+v.getString("type")+" · "+v.getString("name")+" · "+show("amount")+" g · 열량 "+run{
            val n=v.optJSONObject("nutrition");val value=(n?.optJSONObject("correction")?:n?.optJSONObject("original"))?.opt("kcal")
            if(value==null||value==JSONObject.NULL)"미기록" else "$value kcal"
        }
        "workout"->v.getString("date")+" · "+v.getString("exercise")+" · "+v.getJSONArray("sets").length()+"세트"
        "session"->v.getString("date")+" · "+JSONObject(v.getString("state")).let{it.getString("phase")+" · "+it.getJSONArray("completed").length()+"세트"}
        "report-selection"->v.getString("period")+" · "+v.getJSONArray("factIds").length()+"개 항목"
        else->ArchivedRuntimeReport.decode(raw).metrics.let{it.window.start.toString()+" ~ "+it.asOf+" · 운동 "+it.workoutSessions+"건 · 식단 "+it.mealCount+"건"}
    }
}
@Composable private fun SyncButton(label:String,tag:String,enabled:Boolean,onClick:()->Unit){
    OutlinedButton(onClick=onClick,enabled=enabled,modifier=Modifier.fillMaxWidth().heightIn(min=48.dp).testTag(tag)){Text(label)}
}
@Composable internal fun RuntimeRecordSyncControls(account:RuntimeAccountStatus,access:RuntimeRecordAccess,client:RuntimeRecordSyncClient,
    outerBusy:Boolean,onRefresh:()->Unit){
    var open by remember{mutableStateOf(false)}
    if("recordSync" !in account.features){
        Text("서버 기록 동기화는 아직 활성화되지 않았습니다.",modifier=Modifier.testTag("runtime_sync_disabled"));return
    }
    SyncButton("기록 백업·동기화","runtime_sync_open",!outerBusy){open=true}
    if(open)Dialog(onDismissRequest={},properties=DialogProperties(usePlatformDefaultWidth=false,
        dismissOnBackPress=false,dismissOnClickOutside=false,securePolicy=SecureFlagPolicy.SecureOn)){
        Surface(Modifier.fillMaxSize()){
            RuntimeRecordSyncContent(account,access,client,outerBusy,onRefresh){open=false}
        }
    }
}
@Composable internal fun RuntimeRecordSyncContent(account:RuntimeAccountStatus,access:RuntimeRecordAccess,
    client:RuntimeRecordSyncClient,outerBusy:Boolean,onRefresh:()->Unit,onClose:()->Unit){
    val ctx=LocalContext.current.applicationContext
    val scope=rememberCoroutineScope()
    val repo=remember(access.uid){RuntimeRecordRepository(ctx,access.uid,access.currentUid,access.healthAllowed)}
    val latestAccount by rememberUpdatedState(account)
    val latestAccess by rememberUpdatedState(access)
    val latestBusy by rememberUpdatedState(outerBusy)
    val refresh by rememberUpdatedState(onRefresh)
    var meta by remember{mutableStateOf<SyncMetadata?>(null)}
    var preview by remember{mutableStateOf<SyncPreview?>(null)}
    var choices by remember{mutableStateOf<Map<SyncKey,SyncChoice>>(emptyMap())}
    var busy by remember{mutableStateOf(false)}
    var notice by remember{mutableStateOf("")}
    var consentDialog by remember{mutableStateOf<Boolean?>(null)}
    var eraseDialog by remember{mutableStateOf(false)}
    var applyDialog by remember{mutableStateOf(false)}
    var showChanges by remember{mutableStateOf(false)}
    var changePage by remember{mutableIntStateOf(0)}
    var conflictPage by remember{mutableIntStateOf(0)}
    var transfer by remember{mutableStateOf<Triple<String,Int,Int>?>(null)}
    val pageSize=20
    val bulk="recordSyncV2" in account.features
    val locked=busy||outerBusy
    fun owner()=latestAccess.uid==access.uid&&latestAccess.currentUid()==access.uid&&latestAccount.registered&&
        "recordSync" in latestAccount.features&&!latestBusy
    fun allowed()=owner()&&latestAccess.healthAllowed()
    fun clearPreview(){preview=null;choices=emptyMap();applyDialog=false;showChanges=false;changePage=0;conflictPage=0}
    LaunchedEffect(account.accountRevision,account.features){meta=null;clearPreview()}
    fun run(action:suspend()->Unit){
        if(busy||!owner())return
        busy=true;notice=""
        scope.launch{
            try{action()}
            catch(e:CancellationException){throw e}
            catch(_:Exception){
                meta=null;clearPreview()
                notice="요청 결과를 확정하지 못했습니다. 기록은 자동으로 다시 전송하지 않습니다. 서버 상태와 변경 사항을 다시 확인해 주세요."
            }finally{busy=false;transfer=null}
        }
    }
    BackHandler{if(!locked)onClose()}
    Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement=Arrangement.spacedBy(12.dp)){
        Text("기록 백업·동기화",style=MaterialTheme.typography.headlineMedium)
        Text("운동·신체·식단 기록과 저장된 보고서를 같은 계정의 서버 백업에 암호화해 보관합니다. 명시적으로 확인할 때만 동기화합니다. 외부 AI에는 전송하지 않습니다.")
        Text(if(bulk)"삭제 표시 포함 최대 4,000개·2 MiB. 백업은 분할 조회하며 변경된 기록만 전송합니다. 진행 중인 운동은 먼저 완료 또는 종료하세요." else "기존 백업 한도: 삭제 표시 포함 최대 256개·384 KiB. 진행 중인 운동은 먼저 완료 또는 종료하세요.")
        Text("비공개 사진, 운동 계획 캐시 및 로그인 정보는 이 백업에 포함되지 않습니다.")
        SyncButton("서버 백업 상태 확인","runtime_sync_status",!locked&&owner()){run{
            clearPreview();val value=client.status(access.uid);check(owner());meta=value
            notice="서버 백업 상태를 확인했습니다."
        }}
        val progressState=transfer
        if(progressState!=null){
            val (label,done,total)=progressState
            Text(label+" · "+done+"/"+total+"개 분할",modifier=Modifier.testTag("runtime_sync_progress"))
            if(total>0)LinearProgressIndicator(progress={done.toFloat()/total},modifier=Modifier.fillMaxWidth())
            else if(locked)LinearProgressIndicator(Modifier.fillMaxWidth())
        }else if(locked)LinearProgressIndicator(Modifier.fillMaxWidth())
        if(notice.isNotBlank())Text(notice,modifier=Modifier.testTag("runtime_sync_notice"))
        val current=meta
        if(current!=null){
            Text("백업 동의: "+if(current.consent)"동의" else "미동의",modifier=Modifier.testTag("runtime_sync_consent_state"))
            Text(if(current.exists)"서버 백업 있음 · 기록 및 삭제 표시 "+current.count+"개 · 버전 "+current.revision
                else if(current.epoch>0)"서버 백업이 삭제된 상태입니다." else "서버에 저장된 백업이 없습니다.")
            SyncButton(if(current.consent)"백업 동의 철회" else "백업 동의","runtime_sync_consent",
                !locked&&owner()&&(current.consent||allowed())){consentDialog=!current.consent}
            if(current.exists)SyncButton("서버 백업 전체 삭제","runtime_sync_erase",!locked&&owner()){eraseDialog=true}
            if(current.consent&&allowed())SyncButton("동기화 변경 사항 확인","runtime_sync_preview",!locked){run{
                clearPreview()
                val local=repo.localSyncSnapshot()
                check(allowed())
                val remote=if(bulk)client.readBulk(access.uid,{allowed()&&"recordSyncV2" in latestAccount.features}){done,total->
                    transfer=Triple("서버 백업 조회",done,total)
                }else client.read(access.uid)
                check(allowed())
                val prepared=withContext(Dispatchers.Default){previewSync(local,remote)}
                check(allowed());meta=remote.meta;preview=prepared
                notice="변경 사항을 확인했습니다. 아래에서 적용 여부를 선택하세요."
            }}
            else Text("새 백업과 복원은 별도 동의 및 건강정보 처리 동의 후 가능합니다. 동의 철회 후 서버 백업 삭제는 계속 가능합니다.")
        }
        preview?.let{value->
            HorizontalDivider()
            Text("동기화 미리보기",style=MaterialTheme.typography.titleLarge)
            Text("이 기기 "+value.local.bundle.live.size+"개 · 서버 "+value.remote.bundle.live.size+"개")
            val before=remember(value){value.local.bundle.entries.associateBy{it.key}}
            val remoteBefore=remember(value){value.remote.bundle.entries.associateBy{it.key}}
            val changed=remember(value){value.merged.filter{e->e!=before[e.key]||e!=remoteBefore[e.key]}}
            Text("충돌 없이 합칠 수 있는 변경 "+changed.size+"개 · 충돌 "+value.conflicts.size+"개",
                modifier=Modifier.testTag("runtime_sync_conflicts"))
            if(changed.isNotEmpty()){
                SyncButton(if(showChanges)"변경 항목 접기" else "변경 항목 상세 확인","runtime_sync_changes",!locked){showChanges=!showChanges}
                if(showChanges){
                    Text("변경 항목 "+(changePage*pageSize+1)+"~"+minOf((changePage+1)*pageSize,changed.size)+" / "+changed.size)
                    changed.drop(changePage*pageSize).take(pageSize).forEach{e->key(e.key){
                        Text(kindLabel(e.key.kind)+" · "+if(e.value==null)"삭제 표시" else syncDescription(e))
                        if(e!=before[e.key])Text("이 기기에도 반영")
                        if(e!=remoteBefore[e.key])Text("서버에도 반영")
                    }}
                    Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                        TextButton(onClick={changePage--},enabled=!locked&&changePage>0){Text("이전 변경")}
                        TextButton(onClick={changePage++},enabled=!locked&&(changePage+1)*pageSize<changed.size,
                            modifier=Modifier.testTag("runtime_sync_changes_next")){Text("다음 변경")}
                    }
                }
            }
            if(value.remote.meta.epoch!=(value.local.baseline?.epoch?:0L))
                Text("서버 백업 삭제 이력이 확인됐습니다. 이전 기기 기록은 직접 선택하지 않으면 다시 올리지 않습니다.")
            if(value.conflicts.isNotEmpty())Text("충돌 선택 "+choices.size+" / "+value.conflicts.size+"개")
            value.conflicts.drop(conflictPage*pageSize).take(pageSize).forEachIndexed{offset,c->key(c.key){
                val i=conflictPage*pageSize+offset
                HorizontalDivider()
                Text(kindLabel(c.key.kind),style=MaterialTheme.typography.titleMedium)
                Text("이 기기: "+syncDescription(c.local))
                Text("서버: "+syncDescription(c.remote))
                Row(horizontalArrangement=Arrangement.spacedBy(4.dp)){
                    RadioButton(choices[c.key]==SyncChoice.DEVICE,{choices=choices+(c.key to SyncChoice.DEVICE)},enabled=!locked,
                        modifier=Modifier.testTag("runtime_sync_device_$i"))
                    Text("이 기기 값")
                }
                Row(horizontalArrangement=Arrangement.spacedBy(4.dp)){
                    RadioButton(choices[c.key]==SyncChoice.SERVER,{choices=choices+(c.key to SyncChoice.SERVER)},enabled=!locked,
                        modifier=Modifier.testTag("runtime_sync_server_$i"))
                    Text("서버 값")
                }
            }}
            if(value.conflicts.size>pageSize)Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                TextButton(onClick={conflictPage--},enabled=!locked&&conflictPage>0){Text("이전 충돌")}
                TextButton(onClick={conflictPage++},enabled=!locked&&(conflictPage+1)*pageSize<value.conflicts.size,
                    modifier=Modifier.testTag("runtime_sync_conflicts_next")){Text("다음 충돌")}
            }
            val ready=choices.size==value.conflicts.size
            val desired=remember(value,choices,bulk){if(ready)runCatching{value.resolve(choices).also{
                require(bulk||legacySyncFits(it))
                changedSyncEntries(value.remote.bundle,it)
            }}.getOrNull()else null}
            if(ready){
                if(desired!=null){
                    val wanted=desired.live.map{it.key}.toSet()
                    val removed=before.keys.count{it !in wanted}
                    val uploads=changedSyncEntries(value.remote.bundle,desired).size
                    Text("적용 후 기록 "+desired.live.size+"개 · 이 기기에서 제거될 기록 "+removed+"개")
                    if(bulk)Text("서버에 전송할 변경 기록 "+uploads+"개")
                }else Text("합친 백업이 현재 저장 한도를 초과하거나 일치하지 않습니다. 기존 기록은 유지됩니다.")
            }
            SyncButton("확인한 변경 사항 적용","runtime_sync_apply",!locked&&allowed()&&ready&&desired!=null){
                applyDialog=true
            }
            SyncButton("미리보기 취소","runtime_sync_cancel",!locked){clearPreview()}
        }
        SyncButton("닫기","runtime_sync_close",!locked,onClose)
    }
    consentDialog?.let{accepted->AlertDialog(onDismissRequest={consentDialog=null},
        title={Text(if(accepted)"서버 기록 백업 동의" else "백업 동의 철회")},
        text={Text(if(accepted)"건강·운동·식단 및 보고서를 서버에 암호화 보관하는 데 동의합니다. 동의만으로 업로드되지 않으며 동기화 적용을 별도로 확인합니다."
            else "새 백업과 복원은 중단됩니다. 기존 서버 백업은 자동 삭제되지 않으므로 필요한 경우 직접 삭제하세요.")},
        confirmButton={TextButton(onClick={
            consentDialog=null;val expected=meta?:return@TextButton
            clearPreview()
            run{val result=client.consent(access.uid,expected,accepted);check(owner());meta=result;notice="백업 동의 상태를 저장했습니다.";refresh()}
        },enabled=!locked,modifier=Modifier.testTag("runtime_sync_confirm_consent")){Text(if(accepted)"동의" else "철회")}},
        dismissButton={TextButton(onClick={consentDialog=null}){Text("취소")}})}
    if(eraseDialog)AlertDialog(onDismissRequest={eraseDialog=false},title={Text("서버 백업 전체 삭제")},
        text={Text("현재 계정의 서버 백업을 삭제합니다. 이 기기의 기록은 삭제하지 않습니다. 삭제된 백업은 복구할 수 없으며 이전 기기에서 새로 올릴 때도 직접 확인해야 합니다.")},
        confirmButton={TextButton(onClick={
            eraseDialog=false;val expected=meta?:return@TextButton;clearPreview()
            run{val result=client.erase(access.uid,expected);check(owner());meta=result;notice="서버 백업 삭제를 확인했습니다. 이 기기의 기록은 유지됩니다."}
        },enabled=!locked,modifier=Modifier.testTag("runtime_sync_confirm_erase")){Text("서버 백업 삭제")}},
        dismissButton={TextButton(onClick={eraseDialog=false}){Text("취소")}})
    if(applyDialog)AlertDialog(onDismissRequest={applyDialog=false},title={Text("동기화 적용 확인")},
        text={Text("확인한 변경과 충돌 선택을 이 기기 및 서버 백업에 반영합니다. 선택된 삭제 항목은 제거됩니다. 다른 기기에서 동시에 수정한 경우 새로 확인해야 합니다.")},
        confirmButton={TextButton(onClick={
            applyDialog=false
            val value=preview?:return@TextButton
            val selection=choices
            if(!allowed())return@TextButton
            run{
                val desired=withContext(Dispatchers.Default){value.resolve(selection).also{require(bulk||legacySyncFits(it))}}
                check(allowed()&&repo.localSyncSnapshot()==value.local)
                val result=if(desired==value.remote.bundle){
                    val latest=client.status(access.uid);check(latest==value.remote.meta);latest
                }else{
                    val written=if(bulk)client.writeBulk(access.uid,value.remote,desired,{allowed()&&"recordSyncV2" in latestAccount.features}){done,total->
                        transfer=Triple(if(done==total)"변경분 전송 완료 · 최종 확인" else "변경분 전송",done,total)
                    }else client.write(access.uid,value.remote.meta,desired)
                    check(allowed())
                    check(client.status(access.uid)==written)
                    written
                }
                check(allowed())
                if(result.exists)repo.applySync(value.local,result,desired)
                else check(desired.entries.isEmpty()&&value.local.bundle.entries.isEmpty())
                check(allowed())
                clearPreview();meta=result
                notice="기기 기록과 서버 백업의 동기화를 확인했습니다."
            }
        },enabled=!locked,modifier=Modifier.testTag("runtime_sync_confirm_apply")){Text("적용")}},
        dismissButton={TextButton(onClick={applyDialog=false}){Text("취소")}})
}
