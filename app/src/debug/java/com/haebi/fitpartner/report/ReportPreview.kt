package com.haebi.fitpartner.report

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
import kotlinx.coroutines.CancellationException
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale

private fun ReportPeriod.label()=when(this){ReportPeriod.DAILY->"일간";ReportPeriod.WEEKLY->"주간";ReportPeriod.MONTHLY->"월간"}
private fun number(v:Double?)=v?.let{String.format(Locale.KOREA,"%,.1f",it)}?:"기록 없음"

@Composable fun ReportPreviewEntry(){
    var open by remember{mutableStateOf(false)}
    OutlinedButton(onClick={open=true},modifier=Modifier.fillMaxWidth().heightIn(min=48.dp).testTag("report_open")){Text("보고서 테스트")}
    if(open)Dialog(onDismissRequest={open=false},properties=DialogProperties(usePlatformDefaultWidth=false)){
        Surface(Modifier.fillMaxSize()){ReportPreviewContent(onClose={open=false})}
    }
}

@Composable internal fun ReportPreviewContent(onClose:()->Unit,anchor:LocalDate=LocalDate.now(ZoneId.of("Asia/Seoul")),dbName:String="fp-demo-records-v1.db"){
    val context=LocalContext.current.applicationContext
    var period by remember{mutableStateOf(ReportPeriod.WEEKLY)}
    var date by remember{mutableStateOf(anchor)}
    var selected by remember{mutableStateOf(false)}
    var result by remember{mutableStateOf<ReportReadback?>(null)}
    var failed by remember{mutableStateOf(false)}
    var loading by remember{mutableStateOf(true)}
    var reload by remember{mutableIntStateOf(0)}
    val window=ReportWindow.of(period,date)
    LaunchedEffect(window,reload,dbName){
        loading=true;failed=false;result=null
        try{result=RoomReportRepository.load(context,window,minOf(anchor,window.end),dbName)}
        catch(e:CancellationException){throw e}catch(_:Exception){failed=true}
        finally{loading=false}
    }
    BackHandler { if(selected)selected=false else onClose() }
    Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).verticalScroll(rememberScrollState()).padding(20.dp),verticalArrangement=Arrangement.spacedBy(12.dp)){
        Text(if(selected)"보고서 상세" else "보고서",style=MaterialTheme.typography.headlineMedium)
        Text("개발용 로컬 기록 집계 · AI 설명 미연결. 실제 건강정보가 아닌 테스트 기록만 조회합니다.")
        if(!selected){
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(6.dp)){
                ReportPeriod.entries.forEach{p->FilterChip(selected=period==p,onClick={period=p},label={Text(p.label())},modifier=Modifier.weight(1f).testTag("report_period_"+p.name))}
            }
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)){
                OutlinedButton(onClick={date=window.start.minusDays(1)},modifier=Modifier.weight(1f)){Text("이전 기간")}
                OutlinedButton(onClick={date=minOf(anchor,window.end.plusDays(1))},enabled=window.end<anchor,modifier=Modifier.weight(1f)){Text("다음 기간")}
            }
        }
        Text("${window.start} ~ ${window.end}",modifier=Modifier.testTag("report_range"))
        if(loading){CircularProgressIndicator();Text("기록을 불러오는 중")}
        else if(failed){Text("기록을 불러오지 못했습니다.",color=MaterialTheme.colorScheme.error);Button(onClick={reload++}){Text("다시 시도")}}
        else result?.let{r->
            val m=r.metrics
            if(!m.hasRecords)Text("선택 기간의 기록이 부족합니다.",modifier=Modifier.testTag("report_empty"))
            Text("운동 기록 ${m.workoutSessions}건 · 상태 기록 ${m.checkInDays}일 · 식단 ${m.mealCount}건",modifier=Modifier.testTag("report_summary"))
            if(r.undatedTerminalSessions>0)Text("날짜 정보가 없는 이전 운동 기록 ${r.undatedTerminalSessions}건은 기간 집계에서 제외했습니다.")
            if(r.incompleteSessions>0)Text("미종료 운동 ${r.incompleteSessions}건은 완료 집계에서 제외했습니다.")
            if(!selected)Button(onClick={selected=true},modifier=Modifier.fillMaxWidth().heightIn(min=48.dp).testTag("report_detail_open")){Text("통계 상세 보기")}
            else{
                HorizontalDivider()
                Text("운동",style=MaterialTheme.typography.titleLarge)
                Text("완료 ${m.completeSessions} · 부분 완료 ${m.partialSessions} · 중단 ${m.stoppedSessions}")
                Text("수행일 ${m.workoutDays}일 · 완료 세트 ${m.completedSets}개")
                Text("계획 수행률: "+(m.planCoverage.percent?.let{"${number(it)}%"}?:"계획 기록 부족"))
                Text("기록된 중량 합계(횟수×kg): "+(m.knownVolumeDeciKg?.let{number(it/10.0)+" kg"}?:"기록 없음")+" · 표본 ${m.volumeSamples}세션")
                HorizontalDivider()
                Text("상태",style=MaterialTheme.typography.titleLarge)
                Text("평균 체중 "+(m.weightAverage.value?.let{number(it/1000)+" kg"}?:"기록 없음")+" · ${m.weightAverage.samples}건")
                Text("기록 간 체중 변화 "+(m.weightChangeGrams?.let{number(it/1000.0)+" kg"}?:"표본 부족"))
                Text("평균 수면 "+(m.sleepAverage.value?.let{number(it/60)+"시간"}?:"기록 없음")+" · ${m.sleepAverage.samples}건")
                Text("평균 수분 "+(m.waterAverage.value?.let{number(it)+" ml"}?:"기록 없음")+" · ${m.waterAverage.samples}건")
                Text("평균 컨디션 "+number(m.conditionAverage.value)+" · ${m.conditionAverage.samples}건")
                HorizontalDivider()
                Text("식단",style=MaterialTheme.typography.titleLarge)
                Text("입력 열량 합계 "+(m.recordedEnergyKcal?.let{"$it kcal"}?:"기록 없음"))
                Text("열량 표본 ${m.energySamples}/${m.mealCount}건 · AI 추정 ${m.estimatedMealCount}건")
                Text("누락된 끼니와 수치는 합계에 포함하지 않습니다.")
                OutlinedButton(onClick={selected=false},modifier=Modifier.fillMaxWidth().testTag("report_detail_back")){Text("보고서 목록")}
            }
        }
        OutlinedButton(onClick={reload++},enabled=!loading,modifier=Modifier.fillMaxWidth().heightIn(min=48.dp)){Text("기록 다시 불러오기")}
        OutlinedButton(onClick=onClose,modifier=Modifier.fillMaxWidth().heightIn(min=48.dp)){Text("닫기")}
    }
}
