package com.haebi.fitpartner.records

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import com.haebi.fitpartner.health.*
import com.haebi.fitpartner.navigation.AppTab
import com.haebi.fitpartner.report.*
import com.haebi.fitpartner.runtime.AiRecordAccess
import com.haebi.fitpartner.session.SetResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.math.BigDecimal
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

private enum class RecordPage(val label:String){HEALTH("신체·식단 기록"),WORKOUT("수동 운동 기록"),REPORT("기록 기반 보고서"),AI_MEAL("AI 식단 추정")}
private data class DeleteTarget(val kind:String,val id:String,val version:RecordVersion)
private fun formatted(v:Int?,places:Int)=v?.let{BigDecimal(it).movePointLeft(places).stripTrailingZeros().toPlainString()}.orEmpty()
private fun scaled(value:String,places:Int):Int?{
    if(value.isBlank())return null
    require(value.matches(Regex(if(places==0)"[0-9]{1,7}" else "[0-9]{1,7}([.][0-9]{1,$places})?")))
    return BigDecimal(value).movePointRight(places).intValueExact()
}
private fun integer(value:String)=scaled(value,0)
private fun mealLabel(type:MealType)=when(type){MealType.BREAKFAST->"아침";MealType.LUNCH->"점심";MealType.DINNER->"저녁";MealType.SNACK->"간식"}

@Composable internal fun RuntimeRecordControls(tab:AppTab,access:RuntimeRecordAccess,zone:String,allowed:Boolean,outerBusy:Boolean,ai:AiRecordAccess?=null){
    val context=LocalContext.current.applicationContext
    val repo=remember(access.uid){RuntimeRecordRepository(context,access.uid,access.currentUid,access.healthAllowed)}
    val scope=rememberCoroutineScope()
    var page by remember{mutableStateOf<RecordPage?>(null)}
    var confirmPurge by remember{mutableStateOf(false)}
    var purging by remember{mutableStateOf(false)}
    var result by remember{mutableStateOf("")}
    fun canPurge()=!purging&&!outerBusy&&access.currentUid()==access.uid
    if(tab==AppTab.STATUS||tab==AppTab.WORKOUT){
        if(!allowed)Text("건강정보 처리 동의 후 기록을 작성하고 조회할 수 있습니다.")
        if(tab==AppTab.STATUS){
            RecordButton("신체·식단 기록","runtime_health_open",allowed&&!outerBusy){page=RecordPage.HEALTH}
            RecordButton("기록 기반 보고서","runtime_report_open",allowed&&!outerBusy){page=RecordPage.REPORT}
            if(ai!=null){
                RecordButton("AI 식단 추정","runtime_ai_meal_open",allowed&&!outerBusy&&ai.canMeal){page=RecordPage.AI_MEAL}
                if(!ai.canMeal)Text("AI 식단 추정은 서버 활성화·AI 동의·이용 권한 확인 후 사용할 수 있습니다.")
            }
        }else RecordButton("수동 운동 기록·내역","runtime_workout_open",allowed&&!outerBusy){page=RecordPage.WORKOUT}
    }
    if(tab==AppTab.SETTINGS){
        Text("이 기기의 운동·건강·식단 기록",style=MaterialTheme.typography.titleMedium)
        Text("서버 백업으로 동기화하지 않은 로컬 기록은 앱 삭제 또는 기기 키 손실 시 복구할 수 없습니다.")
        RecordButton("이 계정의 로컬 기록 전체 삭제","runtime_records_purge",canPurge()){
            if(canPurge()){result="";confirmPurge=true}
        }
        if(purging)LinearProgressIndicator(Modifier.fillMaxWidth())
        if(result.isNotEmpty())Text(result)
    }
    if(confirmPurge)AlertDialog(onDismissRequest={confirmPurge=false},
        title={Text("로컬 기록 전체 삭제")},text={Text("현재 계정의 이 기기 운동·신체·식단 기록, 저장 보고서와 운동 계획을 삭제합니다. 서버 백업이 없으면 복구할 수 없습니다.\n\n다른 계정, 서버 백업·프로필·사진, 내보낸 파일과 로그인 상태는 유지됩니다. 구독은 해지되지 않습니다.",
            modifier=Modifier.testTag("runtime_purge_scope"))},
        confirmButton={TextButton(enabled=canPurge(),modifier=Modifier.testTag("runtime_confirm_local_purge"),onClick={
            confirmPurge=false
            if(!canPurge())return@TextButton
            purging=true;result="";scope.launch{
            try{repo.purge();result="이 계정의 로컬 기록 삭제를 확인했습니다."}
            catch(e:CancellationException){throw e}catch(_:Exception){result="삭제를 확인할 수 없습니다. 다시 시도해 주세요."}
            finally{purging=false}
        }}){Text("삭제")}},dismissButton={TextButton(onClick={confirmPurge=false}){Text("취소")}})
    val selected=page
    if(selected!=null&&allowed)Dialog(onDismissRequest={},properties=DialogProperties(dismissOnBackPress=false,dismissOnClickOutside=false,usePlatformDefaultWidth=false,securePolicy=SecureFlagPolicy.SecureOn)){
        Surface(Modifier.fillMaxSize()){RecordContent(selected,repo,zone,access,ai){page=null}}
    }
}

@Composable private fun RecordButton(label:String,tag:String,enabled:Boolean=true,onClick:()->Unit){
    OutlinedButton(onClick=onClick,enabled=enabled,modifier=Modifier.fillMaxWidth().heightIn(min=48.dp).testTag(tag)){Text(label)}
}
@Composable private fun RecordField(label:String,value:String,onChange:(String)->Unit,tag:String,busy:Boolean=false,decimal:Boolean=false,text:Boolean=false){
    val focus=LocalFocusManager.current
    val keyboard=LocalSoftwareKeyboardController.current
    OutlinedTextField(value,{onChange(it.take(if(text)120 else 12))},label={Text(label)},singleLine=true,enabled=!busy,
        keyboardOptions=KeyboardOptions(keyboardType=if(text)KeyboardType.Text else if(decimal)KeyboardType.Decimal else KeyboardType.Number,
            imeAction=ImeAction.Done),
        keyboardActions=KeyboardActions(onDone={focus.clearFocus();keyboard?.hide()}),
        modifier=Modifier.fillMaxWidth().testTag(tag))
}

@Composable private fun RecordContent(page:RecordPage,repo:RuntimeRecordRepository,zone:String,access:RuntimeRecordAccess,ai:AiRecordAccess?,onClose:()->Unit){
    val today=LocalDate.now(ZoneId.of(zone))
    var date by remember{mutableStateOf(today)}
    var period by remember{mutableStateOf(ReportPeriod.WEEKLY)}
    var data by remember{mutableStateOf<RecordOverview?>(null)}
    var busy by remember{mutableStateOf(true)}
    var aiWorking by remember{mutableStateOf(false)}
    val locked=busy||aiWorking
    var message by remember{mutableStateOf("")}
    var error by remember{mutableStateOf(false)}
    var generation by remember{mutableIntStateOf(0)}
    var target by remember{mutableStateOf<DeleteTarget?>(null)}
    val scope=rememberCoroutineScope()
    val focus=LocalFocusManager.current
    val keyboard=LocalSoftwareKeyboardController.current
    suspend fun reload(){
        data=repo.overview(date,period,today);generation++
    }
    fun execute(label:String,action:suspend()->Unit){
        if(locked||data==null)return
        focus.clearFocus();keyboard?.hide()
        busy=true;error=false;message=""
        scope.launch{
            try{action();reload();message=label}
            catch(e:CancellationException){throw e}
            catch(_:Exception){data=null;error=true;message="입력값, 저장 충돌 또는 기기 저장 상태를 확인해 주세요. 기록을 다시 불러온 뒤 수정할 수 있습니다."}
            finally{busy=false}
        }
    }
    fun requestReload(){
        if(busy)return
        busy=true;message="";error=false
        scope.launch{
            try{reload()}catch(e:CancellationException){throw e}catch(_:Exception){data=null;error=true;message="기록을 읽지 못했습니다. 계정·동의 또는 저장 상태를 확인해 주세요."}
            finally{busy=false}
        }
    }
    LaunchedEffect(date,period){
        busy=true;data=null;message="";error=false
        try{reload()}catch(e:CancellationException){throw e}catch(_:Exception){error=true;message="기록을 불러오지 못했습니다."}
        finally{busy=false}
    }
    BackHandler{if(!locked)onClose()}
    Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).imePadding().verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement=Arrangement.spacedBy(12.dp)){
        Text(page.label,style=MaterialTheme.typography.headlineMedium)
        Text("기록은 이 기기에 저장됩니다. AI 요청은 별도 동의와 확인 후에만 실행됩니다.")
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
            TextButton(onClick={busy=true;date=date.minusDays(1)},enabled=!locked){Text("이전 날짜")}
            Text(date.toString(),modifier=Modifier.testTag("runtime_record_date"))
            TextButton(onClick={busy=true;date=date.plusDays(1)},enabled=!locked&&date<today){Text("다음 날짜")}
        }
        if(page==RecordPage.REPORT){
            Row(horizontalArrangement=Arrangement.spacedBy(6.dp)){
                listOf(ReportPeriod.DAILY to "일간",ReportPeriod.WEEKLY to "주간",ReportPeriod.MONTHLY to "월간").forEach{(p,label)->
                    FilterChip(selected=period==p,onClick={if(period!=p){busy=true;period=p}},enabled=!locked,label={Text(label)})
                }
            }
        }
        if(locked)LinearProgressIndicator(Modifier.fillMaxWidth())
        if(message.isNotBlank())Text(message,color=if(error)MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,modifier=Modifier.testTag("runtime_record_message"))
        val loaded=data
        if(loaded==null&&!busy)RecordButton("기록 다시 불러오기","runtime_record_reload"){requestReload()}
        if(loaded!=null)key(generation){
            when(page){
                RecordPage.HEALTH->HealthForm(loaded.day,date,zone,busy,
                    saveCheck={rev,v->execute("신체 기록을 저장했습니다."){repo.saveCheckIn(rev,v)}},
                    saveMeal={rev,v->execute("식단 기록을 저장했습니다."){repo.saveMeal(rev,v)}},
                    delete={target=it},invalid={error=true;message="입력값을 확인해 주세요."})
                RecordPage.WORKOUT->WorkoutForm(loaded.day,date,zone,busy,
                    save={rev,v->execute("운동 기록을 저장했습니다."){repo.saveWorkout(rev,v)}},delete={target=it},
                    invalid={error=true;message="운동명, 세트 수, 반복 수와 중량을 확인해 주세요."})
                RecordPage.REPORT->{
                    ReportContent(loaded.report)
                    if(loaded.report.hasRecords)RuntimeReportAiContent(loaded.report,repo,access,ai,locked,{aiWorking=it})
                    RuntimeReportArchiveControls(loaded.report,repo,access,locked,{aiWorking=it})
                }
                RecordPage.AI_MEAL->if(ai!=null)RuntimeMealAiContent(date,zone,access,ai,locked,{aiWorking=it}){v->
                    execute("확인한 AI 식단 추정값을 저장했습니다."){repo.saveConfirmedEstimate(v)}
                }else Text("AI 식단 추정을 이용할 수 없습니다.")
            }
        }
        RecordButton("닫기","runtime_record_close",!locked){onClose()}
    }
    target?.let{t->
        AlertDialog(onDismissRequest={target=null},title={Text("기록 삭제")},text={Text("선택한 로컬 기록을 삭제합니다. 복구할 수 없습니다.")},
            confirmButton={TextButton(onClick={target=null;execute("기록을 삭제했습니다."){repo.remove(t.kind,t.id,t.version)}}){Text("삭제")}},
            dismissButton={TextButton(onClick={target=null}){Text("취소")}})
    }
}

@Composable private fun HealthForm(day:RecordDay,date:LocalDate,zone:String,busy:Boolean,saveCheck:(RecordVersion?,DailyCheckIn)->Unit,saveMeal:(RecordVersion?,MealRecord)->Unit,
    delete:(DeleteTarget)->Unit,invalid:()->Unit){
    val check=day.checkIn
    var weight by remember{mutableStateOf(formatted(check?.value?.weightGrams,3))}
    var sleep by remember{mutableStateOf(check?.value?.sleepMinutes?.toString().orEmpty())}
    var water by remember{mutableStateOf(check?.value?.waterMl?.toString().orEmpty())}
    var condition by remember{mutableStateOf(check?.value?.condition?.toString().orEmpty())}
    Text("선택 날짜의 상태",style=MaterialTheme.typography.titleLarge)
    Text("비워 둔 항목은 미기록입니다. 입력 범위는 오류 방지용이며 건강 목표가 아닙니다.")
    RecordField("체중 (kg)",weight,{weight=it},"runtime_weight",busy,true)
    RecordField("수면 (분)",sleep,{sleep=it},"runtime_sleep",busy)
    RecordField("수분 (ml)",water,{water=it},"runtime_water",busy)
    RecordField("컨디션 (1~5)",condition,{condition=it},"runtime_condition",busy)
    RecordButton("신체 기록 저장","runtime_save_check",!busy){
        val value=runCatching{DailyCheckIn(date,zone,scaled(weight,3),integer(sleep),integer(condition),integer(water))}.getOrNull()
        if(value==null)invalid()else saveCheck(check?.version,value)
    }
    if(check!=null)RecordButton("신체 기록 삭제","runtime_delete_check",!busy){delete(DeleteTarget("checkin",date.toString(),check.version))}
    HorizontalDivider()
    Text("식단 기록",style=MaterialTheme.typography.titleLarge)
    var edit by remember{mutableStateOf<RecordValue<MealRecord>?>(null)}
    var name by remember{mutableStateOf("")}
    var amount by remember{mutableStateOf("")}
    var kcal by remember{mutableStateOf("")}
    var protein by remember{mutableStateOf("")}
    var carbs by remember{mutableStateOf("")}
    var fat by remember{mutableStateOf("")}
    var type by remember{mutableStateOf(MealType.LUNCH)}
    fun select(row:RecordValue<MealRecord>?){
        edit=row;val v=row?.value;val n=v?.nutrition?.effective
        name=v?.foodName.orEmpty();amount=v?.amountGrams?.toString().orEmpty();kcal=n?.energyKcal?.toString().orEmpty()
        protein=formatted(n?.proteinDeciGrams,1);carbs=formatted(n?.carbsDeciGrams,1);fat=formatted(n?.fatDeciGrams,1);type=v?.type?:MealType.LUNCH
    }
    if(day.meals.isEmpty())Text("등록한 식단이 없습니다.")
    day.meals.forEach{row->
        Text(mealLabel(row.value.type)+" · "+row.value.foodName,style=MaterialTheme.typography.titleMedium)
        val nutrition=row.value.nutrition
        val source=when(nutrition?.source){
            NutritionSource.AI_ESTIMATE->"AI 추정 중간값"
            NutritionSource.USER_CORRECTED->"사용자 수정값"
            else->"입력값"
        }
        Text(nutrition?.effective?.energyKcal?.let{"$source · $it kcal"}?:"열량 미입력")
        nutrition?.estimateRange?.let{r->Text("원래 AI 추정 범위: "+r.lower.energyKcal+"~"+r.upper.energyKcal+" kcal",style=MaterialTheme.typography.bodySmall)}
        Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
            TextButton(onClick={select(row)},enabled=!busy){Text("수정")}
            TextButton(onClick={delete(DeleteTarget("meal",row.value.id,row.version))},enabled=!busy){Text("삭제")}
        }
        HorizontalDivider()
    }
    Text(if(edit==null)"새 식단" else "식단 수정",style=MaterialTheme.typography.titleMedium)
    MealType.entries.chunked(2).forEach{items->
        Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){items.forEach{t->FilterChip(selected=type==t,onClick={type=t},enabled=!busy,label={Text(mealLabel(t))})}}
    }
    val originalAi=edit?.value?.nutrition?.takeIf{it.originalSource==NutritionSource.AI_ESTIMATE}
    if(originalAi!=null)Text("AI 추정의 원래 음식과 분량은 유지됩니다. 다른 음식은 새 식단으로 등록하세요. 영양값은 직접 수정할 수 있습니다.")
    RecordField("음식명",name,{name=it},"runtime_meal_name",busy||originalAi!=null,text=true)
    RecordField("섭취량 (g, 선택)",amount,{amount=it},"runtime_meal_amount",busy||originalAi!=null)
    RecordField("열량 (kcal, 선택)",kcal,{kcal=it},"runtime_meal_kcal",busy)
    RecordField("단백질 (g, 선택)",protein,{protein=it},"runtime_meal_protein",busy,true)
    RecordField("탄수화물 (g, 선택)",carbs,{carbs=it},"runtime_meal_carbs",busy,true)
    RecordField("지방 (g, 선택)",fat,{fat=it},"runtime_meal_fat",busy,true)
    RecordButton("식단 저장","runtime_save_meal",!busy){
        val v=runCatching{
            val energy=integer(kcal);val p=scaled(protein,1);val c=scaled(carbs,1);val f=scaled(fat,1)
            val nutrition=if(listOf(energy,p,c,f).all{it==null})originalAi?.copy(correction=null) else{
                val entered=Nutrients(energy,p,c,f)
                if(originalAi==null)NutritionEntry(entered,NutritionSource.USER_ENTERED)
                else originalAi.copy(correction=entered.takeIf{it!=originalAi.original})
            }
            MealRecord(edit?.value?.id?:UUID.randomUUID().toString(),date,zone,type,name.trim(),integer(amount),nutrition)
        }.getOrNull()
        if(v==null)invalid()else saveMeal(edit?.version,v)
    }
    if(edit!=null)RecordButton("새 식단 입력","runtime_meal_cancel",!busy){select(null)}
}

@Composable private fun WorkoutForm(day:RecordDay,date:LocalDate,zone:String,busy:Boolean,save:(RecordVersion?,ManualWorkout)->Unit,delete:(DeleteTarget)->Unit,invalid:()->Unit){
    var edit by remember{mutableStateOf<RecordValue<ManualWorkout>?>(null)}
    var exercise by remember{mutableStateOf("")}
    var planned by remember{mutableStateOf("")}
    var sets by remember{mutableStateOf<List<SetResult>>(emptyList())}
    var reps by remember{mutableStateOf("")}
    var load by remember{mutableStateOf("")}
    var rpe by remember{mutableStateOf("")}
    var stop by remember{mutableStateOf<WorkoutOutcome?>(null)}
    fun select(row:RecordValue<ManualWorkout>?){
        edit=row;val v=row?.value;exercise=v?.exercise.orEmpty();planned=v?.plannedSets?.toString().orEmpty()
        sets=v?.sets.orEmpty();stop=v?.outcome?.takeIf{it==WorkoutOutcome.ABORTED||it==WorkoutOutcome.SAFETY_STOP}
        reps="";load="";rpe=""
    }
    Text("수행한 운동만 기록합니다. 통증이나 이상 증상이 있으면 운동을 중단하세요. 자동 운동 추천이나 자세 판정은 제공하지 않습니다.")
    if(day.workouts.isEmpty()&&day.guidedSessions.isEmpty())Text("등록한 운동이 없습니다.")
    if(day.guidedSessions.isNotEmpty()){
        Text("안내 운동 기록",style=MaterialTheme.typography.titleLarge)
        day.guidedSessions.forEach{row->key(row.value.state.sessionId){
            val state=row.value.state
            Text("완료 세트 "+state.completed.size+"/"+state.plan.exercises.sumOf{it.sets})
            Text(when(state.phase){
                com.haebi.fitpartner.session.Phase.COMPLETE->"진행 완료"
                com.haebi.fitpartner.session.Phase.SAFETY_STOP->"위험 신호 중단"
                com.haebi.fitpartner.session.Phase.ABORTED->"종료"
                else->"저장된 진행 기록"
            })
            TextButton(onClick={delete(DeleteTarget("session",state.plan.id,row.version))},enabled=!busy){Text("기록 삭제")}
            HorizontalDivider()
        }}
    }
    day.workouts.forEach{row->
        Text(row.value.exercise,style=MaterialTheme.typography.titleMedium)
        Text("완료 "+row.value.sets.size+"/"+row.value.plannedSets+"세트")
        Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
            TextButton(onClick={select(row)},enabled=!busy){Text("수정")}
            TextButton(onClick={delete(DeleteTarget("workout",row.value.id,row.version))},enabled=!busy){Text("삭제")}
        }
        HorizontalDivider()
    }
    Text(if(edit==null)"새 운동 기록" else "운동 기록 수정",style=MaterialTheme.typography.titleLarge)
    RecordField("운동명",exercise,{exercise=it.take(80)},"runtime_exercise",busy,text=true)
    RecordField("본인이 계획한 세트 수 (1~32)",planned,{planned=it},"runtime_planned_sets",busy)
    sets.forEachIndexed{index,s->
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
            Text((index+1).toString()+"세트 · "+s.reps+"회"+(s.weightDeciKg?.let{" · "+formatted(it,1)+" kg"}?:" · 중량 미기록"))
            TextButton(onClick={sets=sets.filterIndexed{i,_->i!=index}},enabled=!busy){Text("제거")}
        }
    }
    RecordField("반복 횟수",reps,{reps=it},"runtime_set_reps",busy)
    RecordField("중량 (kg, 선택)",load,{load=it},"runtime_set_weight",busy,true)
    RecordField("자각 운동 강도 (1~10, 선택)",rpe,{rpe=it},"runtime_set_rpe",busy)
    RecordButton("수행 세트 추가","runtime_add_set",!busy&&sets.size<32){
        val s=runCatching{SetResult(requireNotNull(integer(reps)),scaled(load,1),integer(rpe))}.getOrNull()
        if(s==null)invalid()else{sets=sets+s;reps="";load="";rpe=""}
    }
    listOf(null to "정상 기록",WorkoutOutcome.ABORTED to "일반 중단",WorkoutOutcome.SAFETY_STOP to "위험 신호로 중단").forEach{(v,label)->
        FilterChip(selected=stop==v,onClick={stop=v},enabled=!busy,label={Text(label)})
    }
    RecordButton("운동 기록 저장","runtime_save_workout",!busy){
        val v=runCatching{
            require(reps.isBlank()&&load.isBlank()&&rpe.isBlank()){"Unadded set"}
            val count=requireNotNull(integer(planned))
            val outcome=stop?:if(sets.size==count)WorkoutOutcome.COMPLETE else WorkoutOutcome.PARTIAL
            ManualWorkout(edit?.value?.id?:UUID.randomUUID().toString(),date,zone,exercise.trim(),count,sets.toList(),outcome)
        }.getOrNull()
        if(v==null)invalid()else save(edit?.version,v)
    }
    if(edit!=null)RecordButton("새 운동 입력","runtime_workout_cancel",!busy){select(null)}
}
@Composable private fun ReportContent(m:ReportMetrics){
    Text(m.window.start.toString()+" ~ "+m.asOf,style=MaterialTheme.typography.titleLarge)
    if(!m.hasRecords){Text("선택 기간의 기록이 없습니다.",modifier=Modifier.testTag("runtime_report_empty"));return}
    Text("운동 기록 "+m.workoutSessions+"건 · 신체 기록 "+m.checkInDays+"일 · 식단 "+m.mealCount+"건",modifier=Modifier.testTag("runtime_report_counts"))
    Text("AI 생성이 아닌 기기 내 기록 계산 결과입니다. 식단 열량은 입력된 기록의 합계이며 전체 섭취량을 의미하지 않습니다.")
    ReportExplanation.facts(m).values.forEach{Text(it)}
    if(m.weightAverage.value==null)Text("체중: 미기록")
    if(m.recordedEnergyKcal==null)Text("열량: 미기록")
    Text(if(m.planCoverage.scheduled==null)"계획 수행률: 전체 기간에 해당하는 저장 계획이 없습니다." else "계획 수행률은 이 기기에 마지막으로 저장된 계획의 일정과 완료 운동을 기준으로 계산합니다.",style=MaterialTheme.typography.bodySmall)
}
