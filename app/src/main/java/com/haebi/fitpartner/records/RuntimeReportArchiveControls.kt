package com.haebi.fitpartner.records

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.haebi.fitpartner.report.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable internal fun RuntimeReportArchiveControls(metrics:ReportMetrics,repo:RuntimeRecordRepository,
    access:RuntimeRecordAccess,outerBusy:Boolean,onBusy:(Boolean)->Unit){
    val scope=rememberCoroutineScope()
    val latestAccess by rememberUpdatedState(access)
    val latestBusy by rememberUpdatedState(outerBusy)
    val latestOnBusy by rememberUpdatedState(onBusy)
    var rows by remember(metrics.window){mutableStateOf<List<RecordValue<ArchivedRuntimeReport>>>(emptyList())}
    var selected by remember(metrics.window){mutableStateOf<ArchivedRuntimeReport?>(null)}
    var deleting by remember{mutableStateOf<RecordValue<ArchivedRuntimeReport>?>(null)}
    var working by remember{mutableStateOf(false)}
    var notice by remember{mutableStateOf("")}
    fun allowed()=latestAccess.uid==access.uid&&latestAccess.currentUid()==access.uid&&latestAccess.healthAllowed()
    suspend fun reload(){val value=repo.reportHistory(metrics.window);check(allowed());rows=value}
    fun run(action:suspend()->Unit){
        if(working||latestBusy||!allowed())return
        working=true;notice="";latestOnBusy(true)
        scope.launch{
            try{action()}
            catch(e:CancellationException){throw e}
            catch(_:Exception){notice="저장된 보고서를 확인하지 못했습니다. 기록과 계정 상태를 새로고침해 주세요."}
            finally{working=false;latestOnBusy(false)}
        }
    }
    LaunchedEffect(metrics.window,metrics.asOf){
        try{reload()}catch(e:CancellationException){throw e}catch(_:Exception){rows=emptyList();notice="보고서 이력을 확인하지 못했습니다."}
    }
    HorizontalDivider()
    Text("보고서 보존",style=MaterialTheme.typography.titleLarge)
    Text("저장 당시의 실제 계산값을 별도로 보관합니다. 원래 기록이 수정되거나 삭제되더라도 저장본은 직접 삭제하기 전까지 유지됩니다.")
    OutlinedButton(onClick={run{
        val archived=repo.archiveReport(metrics);reload();selected=archived.value;notice="현재 계산 결과를 저장했습니다."
    }},enabled=!working&&!outerBusy&&metrics.hasRecords,modifier=Modifier.fillMaxWidth().heightIn(min=48.dp).testTag("runtime_archive_save")){Text("현재 보고서 저장")}
    if(working)LinearProgressIndicator(Modifier.fillMaxWidth())
    if(notice.isNotBlank())Text(notice,modifier=Modifier.testTag("runtime_archive_notice"))
    Text("이 기간 저장본 "+rows.size+"개",modifier=Modifier.testTag("runtime_archive_count"))
    rows.forEachIndexed{i,row->key(row.value.id){
        val m=row.value.metrics
        Text(m.window.start.toString()+" ~ "+m.asOf+" · 운동 "+m.workoutSessions+"건 · 식단 "+m.mealCount+"건")
        Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
            TextButton(onClick={selected=row.value},enabled=!working&&!outerBusy,modifier=Modifier.testTag("runtime_archive_view_$i")){Text("저장본 보기")}
            TextButton(onClick={deleting=row},enabled=!working&&!outerBusy,modifier=Modifier.testTag("runtime_archive_delete_$i")){Text("삭제")}
        }
    }}
    selected?.let{v->
        HorizontalDivider()
        Text("저장된 보고서 (현재 계산값 아님)",style=MaterialTheme.typography.titleMedium,modifier=Modifier.testTag("runtime_archive_selected"))
        Text(v.metrics.window.start.toString()+" ~ "+v.metrics.asOf)
        ReportExplanation.facts(v.metrics).values.forEach{Text(it)}
        if(v.metrics.planCoverage.scheduled==null)Text("계획 수행률: 확인된 전체 일정 없음")
        OutlinedButton(onClick={selected=null},enabled=!working&&!outerBusy,modifier=Modifier.fillMaxWidth()){Text("저장본 닫기")}
    }
    deleting?.let{row->AlertDialog(onDismissRequest={deleting=null},title={Text("저장 보고서 삭제")},
        text={Text("선택한 보고서 저장본만 삭제합니다. 원래 운동·식단·신체 기록은 유지됩니다. 서버 백업에도 반영하려면 동기화를 이용하세요.")},
        confirmButton={TextButton(onClick={deleting=null;run{
            repo.remove("report-archive",row.value.id,row.version)
            if(selected?.id==row.value.id)selected=null
            reload();notice="저장 보고서를 삭제했습니다."
        }},enabled=!working&&!outerBusy,modifier=Modifier.testTag("runtime_archive_confirm_delete")){Text("삭제")}},
        dismissButton={TextButton(onClick={deleting=null}){Text("취소")}})}
}
