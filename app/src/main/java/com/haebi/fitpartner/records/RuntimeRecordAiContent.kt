package com.haebi.fitpartner.records

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.haebi.fitpartner.health.*
import com.haebi.fitpartner.report.*
import com.haebi.fitpartner.runtime.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.util.UUID

@Composable private fun AiButton(label:String,tag:String,enabled:Boolean,onClick:()->Unit){
    OutlinedButton(onClick=onClick,enabled=enabled,modifier=Modifier.fillMaxWidth().heightIn(min=48.dp).testTag(tag)){Text(label)}
}
@Composable internal fun RuntimeMealAiContent(date:LocalDate,zone:String,access:RuntimeRecordAccess,ai:AiRecordAccess,busy:Boolean,
    onWorking:(Boolean)->Unit,onSave:(MealRecord)->Unit){
    val scope=rememberCoroutineScope()
    val focus=LocalFocusManager.current
    val keyboard=LocalSoftwareKeyboardController.current
    val mealId=remember{UUID.randomUUID().toString()}
    var food by remember{mutableStateOf("")}
    var amount by remember{mutableStateOf("")}
    var type by remember{mutableStateOf(MealType.LUNCH)}
    var consent by remember{mutableStateOf(false)}
    var confirmed by remember{mutableStateOf(false)}
    var range by remember{mutableStateOf<NutritionRange?>(null)}
    var notice by remember{mutableStateOf("")}
    var working by remember{mutableStateOf(false)}
    val locked=busy||working
    fun reset(){range=null;consent=false;confirmed=false;notice=""}
    fun authorized()=access.currentUid()==access.uid&&access.healthAllowed()
    val grams=amount.toIntOrNull()?.takeIf{it in 1..2000}
    val name=normalizedFood(food)
    Text("음식명과 먹은 양으로 영양값을 추정합니다.",style=MaterialTheme.typography.titleMedium)
    Text("조리법·제품·실제 분량에 따라 달라지는 참고값입니다. 정확한 영양성분표가 있으면 직접 기록하는 편이 좋습니다.")
    MealType.entries.chunked(2).forEach{types->
        Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){types.forEach{t->
            FilterChip(selected=type==t,onClick={type=t},enabled=!locked,label={Text(when(t){
                MealType.BREAKFAST->"아침";MealType.LUNCH->"점심";MealType.DINNER->"저녁";MealType.SNACK->"간식"
            })})
        }}
    }
    OutlinedTextField(food,{food=it.take(80);reset()},label={Text("음식명")},singleLine=true,enabled=!locked,
        modifier=Modifier.fillMaxWidth().testTag("ai_meal_food"))
    OutlinedTextField(amount,{amount=it.take(4);reset()},label={Text("먹은 양 (g)")},singleLine=true,enabled=!locked,
        keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Number),modifier=Modifier.fillMaxWidth().testTag("ai_meal_grams"))
    Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
        Checkbox(consent,{consent=it},enabled=!locked&&ai.canMeal,modifier=Modifier.testTag("ai_meal_consent"))
        Text("음식명·섭취량만 외부 AI에 보내는 데 동의합니다. 이름·연락처·건강정보를 입력하지 마세요.")
    }
    AiButton("영양값 추정","ai_meal_request",!locked&&ai.canMeal&&consent&&name!=null&&grams!=null&&authorized()){
        val n=name?:return@AiButton;val g=grams?:return@AiButton
        if(working||!consent||!authorized()||!ai.canMeal)return@AiButton
        focus.clearFocus();keyboard?.hide();range=null;confirmed=false;notice=""
        working=true;onWorking(true)
        scope.launch{
            try{
                val key=aiIntentKey("meal-text-v1",ai.account.accountRevision,date.toString(),n,g)
                val r=ai.client.meal(access.uid,n,g,key)
                check(authorized())
                range=r.range
                notice=when{
                    r.range!=null->"추정 범위를 검토해 주세요."
                    r.insufficient->"정보가 부족하여 영양값을 추정하지 못했습니다. 수동 입력을 이용해 주세요."
                    r.status=="settled"->"추정 결과를 제공할 수 없습니다. 수동 입력을 이용해 주세요."
                    else->"요청 상태가 확정되지 않았습니다. 같은 입력으로만 결과를 다시 확인하세요."
                }
            }catch(e:CancellationException){throw e}
            catch(_:Exception){notice="추정 요청을 확인하지 못했습니다. 같은 입력으로 다시 확인하거나 수동 기록을 이용하세요."}
            finally{working=false;onWorking(false)}
        }
    }
    if(notice.isNotBlank())Text(notice,modifier=Modifier.testTag("ai_meal_notice"))
    range?.let{r->
        val lo=r.lower;val hi=r.upper
        Text("열량 "+lo.energyKcal+"~"+hi.energyKcal+" kcal",style=MaterialTheme.typography.titleLarge,modifier=Modifier.testTag("ai_meal_range"))
        Text("단백질 "+requireNotNull(lo.proteinDeciGrams)/10+"~"+requireNotNull(hi.proteinDeciGrams)/10+" g")
        Text("탄수화물 "+requireNotNull(lo.carbsDeciGrams)/10+"~"+requireNotNull(hi.carbsDeciGrams)/10+" g")
        Text("지방 "+requireNotNull(lo.fatDeciGrams)/10+"~"+requireNotNull(hi.fatDeciGrams)/10+" g")
        Text("저장 시 추정 범위와 중간값 "+r.midpoint().energyKcal+" kcal를 보존합니다. 추후 직접 수정할 수 있습니다.")
        Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
            Checkbox(confirmed,{confirmed=it},enabled=!locked,modifier=Modifier.testTag("ai_meal_confirm"))
            Text("추정치이며 실제 측정값이 아님을 확인했습니다.")
        }
        AiButton("확인한 추정값 저장","ai_meal_save",!locked&&confirmed&&authorized()){
            val n=name?:return@AiButton;val g=grams?:return@AiButton
            if(!working&&confirmed&&authorized()){
                confirmed=false
                onSave(MealRecord(mealId,date,zone,type,n,g,NutritionEntry(r.midpoint(),NutritionSource.AI_ESTIMATE,estimateRange=r)))
            }
        }
    }
}

@Composable internal fun RuntimeReportAiContent(metrics:ReportMetrics,repo:RuntimeRecordRepository,access:RuntimeRecordAccess,
    ai:AiRecordAccess?,busy:Boolean,onWorking:(Boolean)->Unit){
    val period=reportPeriodKey(metrics)
    val fingerprint=localFactFingerprint(metrics)
    val scope=rememberCoroutineScope()
    val facts=ReportExplanation.facts(metrics)
    var saved by remember(period,fingerprint){mutableStateOf<RecordValue<SavedReportSelection>?>(null)}
    var loaded by remember(period,fingerprint){mutableStateOf(false)}
    var consent by remember(period,fingerprint){mutableStateOf(false)}
    var notice by remember(period,fingerprint){mutableStateOf("")}
    var working by remember(period,fingerprint){mutableStateOf(false)}
    val locked=busy||working
    fun authorized()=access.currentUid()==access.uid&&access.healthAllowed()
    LaunchedEffect(period,fingerprint){
        try{saved=repo.reportSelection(period);loaded=true}
        catch(e:CancellationException){throw e}
        catch(_:Exception){notice="저장된 AI 항목을 확인하지 못했습니다."}
    }
    HorizontalDivider()
    Text("AI 핵심 항목",style=MaterialTheme.typography.titleLarge)
    Text("AI는 보고서 항목의 종류만 선택합니다. 실제 수치·기록 원문은 기기에서 계산하고 표시합니다.")
    val stored=saved
    if(stored!=null){
        val matching=if(stored.value.matches(metrics))runCatching{ReportExplanation.fromFactIds(metrics,stored.value.factIds)}.getOrNull()else null
        if(matching!=null){
            matching.forEach{Text(it)}
            Text("저장된 AI 항목 선택 · 이 기기의 계산값",modifier=Modifier.testTag("ai_report_saved"))
        }else Text("저장 당시와 기록이 달라졌습니다. 현재 전체 로컬 보고서를 사용하세요.",modifier=Modifier.testTag("ai_report_stale"))
        AiButton("저장된 AI 항목 삭제","ai_report_delete",!locked&&authorized()){
            if(working||!authorized())return@AiButton
            working=true;onWorking(true)
            scope.launch{
                try{repo.remove("report-selection",period,stored.version);saved=null;notice="로컬 AI 항목을 삭제했습니다. 서버 사용량은 복원되지 않습니다."}
                catch(e:CancellationException){throw e}
                catch(_:Exception){notice="삭제 결과를 확인하지 못했습니다."}
                finally{working=false;onWorking(false)}
            }
        }
    }else if(ai!=null&&ai.canReport(metrics.window.period)&&facts.isNotEmpty()&&loaded){
        Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
            Checkbox(consent,{consent=it},enabled=!locked,modifier=Modifier.testTag("ai_report_consent"))
            Text("기록 항목의 종류만 외부 AI에 보내는 데 동의합니다. 같은 기간은 중복 분석하지 않습니다.")
        }
        AiButton("AI 핵심 항목 선택","ai_report_request",!locked&&consent&&authorized()){
            if(working||!consent||!authorized())return@AiButton
            val available=facts.keys.sorted()
            working=true;onWorking(true);notice=""
            scope.launch{
                try{
                    val key=aiIntentKey("local-report-v1",ai.account.accountRevision,period,available.joinToString(","))
                    val response=ai.client.report(access.uid,period,available,key)
                    check(authorized())
                    val ids=response.ids
                    if(ids!=null){
                        ReportExplanation.fromFactIds(metrics,ids)
                        val value=SavedReportSelection(period,fingerprint,ids)
                        val version=repo.saveReportSelection(null,value)
                        saved=RecordValue(version,value)
                    }else notice=if(response.status=="settled")"AI 항목을 제공하지 못했습니다. 전체 로컬 보고서는 유지됩니다."
                        else "요청 상태가 확정되지 않았습니다. 같은 기간의 요청만 다시 확인하세요."
                }catch(e:CancellationException){throw e}
                catch(_:Exception){notice="AI 항목을 확인하지 못했습니다. 이용 권한·한도 또는 이전 요청을 확인하세요."}
                finally{working=false;onWorking(false)}
            }
        }
    }else if(loaded)Text("AI 항목 선택은 이용 권한과 동의가 필요합니다. 무료 체험은 주간 보고서에만 제공됩니다.")
    if(notice.isNotBlank())Text(notice,modifier=Modifier.testTag("ai_report_notice"))
}
