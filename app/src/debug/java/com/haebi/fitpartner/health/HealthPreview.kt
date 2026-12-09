package com.haebi.fitpartner.health

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.haebi.fitpartner.storage.DemoRecordDb
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate

private val demoDate=LocalDate.of(2026,12,9)
private val demoAccess=HealthAccess("fixture-preview",true,true)
private data class DemoHealthView(val check:Versioned<DailyCheckIn>?,val meals:List<MealRecord>)

@Composable fun HealthPreviewEntry(){
    var open by remember { mutableStateOf(false) }
    OutlinedButton(onClick={open=true},modifier=Modifier.fillMaxWidth().heightIn(min=48.dp).testTag("health_preview_open")){
        Text("신체·식단 기록 테스트")
    }
    if(open)Dialog(onDismissRequest={},properties=DialogProperties(dismissOnBackPress=false,dismissOnClickOutside=false,usePlatformDefaultWidth=false)){
        Surface(Modifier.fillMaxSize()){HealthPreviewContent(onClose={open=false})}
    }
}

@Composable internal fun HealthPreviewContent(onClose:()->Unit,dbName:String="fp-demo-records-v1.db"){
    val ctx=LocalContext.current.applicationContext
    val scope=rememberCoroutineScope()
    var data by remember { mutableStateOf<DemoHealthView?>(null) }
    var busy by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    var weight by remember { mutableStateOf("70.0") }
    var sleep by remember { mutableStateOf("420") }
    var water by remember { mutableStateOf("1000") }
    var condition by remember { mutableStateOf("3") }
    var amount by remember { mutableStateOf("150") }
    var kcal by remember { mutableStateOf("250") }
    var type by remember { mutableStateOf(MealType.LUNCH) }
    var confirmDelete by remember { mutableStateOf<String?>(null) }
    suspend fun operation(edit:(RoomHealthRecordRepository)->Unit = {}):DemoHealthView =
        withContext(Dispatchers.IO){
            val db=DemoRecordDb.open(ctx,dbName)
            try {
                val repository=RoomHealthRecordRepository(db)
                edit(repository)
                DemoHealthView(repository.checkIn(demoAccess,demoDate),repository.meals(demoAccess,demoDate,demoDate))
            }finally{db.close()}
        }
    fun execute(label:String,edit:(RoomHealthRecordRepository)->Unit){
        if(busy)return
        busy=true;error=false;message=""
        scope.launch{
            try{data=operation(edit);message=label}
            catch(e:CancellationException){throw e}
            catch(_:Exception){error=true;message="입력 또는 저장 충돌을 확인해 주세요."}
            finally{busy=false}
        }
    }
    fun restoreForm(v:DailyCheckIn?){
        weight=v?.weightGrams?.let{java.math.BigDecimal(it).movePointLeft(3).stripTrailingZeros().toPlainString()}.orEmpty()
        sleep=v?.sleepMinutes?.toString().orEmpty();water=v?.waterMl?.toString().orEmpty();condition=v?.condition?.toString().orEmpty()
    }
    LaunchedEffect(dbName){
        try { data=operation();data?.check?.value?.let(::restoreForm) }
        catch(e:CancellationException){throw e}
        catch(_:Exception){error=true;message="개발용 기록을 불러오지 못했습니다."}
        finally{busy=false}
    }
    BackHandler { if(!busy)onClose() }
    Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).imePadding().verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement=Arrangement.spacedBy(12.dp)){
        Text("신체·식단 기록 테스트",style=MaterialTheme.typography.headlineSmall)
        Text("합성 데이터 전용 개발 화면입니다. 실제 건강정보를 입력하지 마세요. 예시 날짜: 2026-12-09. 로컬 테스트 DB에만 저장됩니다.")
        if(busy)LinearProgressIndicator(Modifier.fillMaxWidth())
        if(message.isNotBlank())Text(message,color=if(error)MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,modifier=Modifier.testTag("health_result"))
        HorizontalDivider()
        Text("일일 상태",style=MaterialTheme.typography.titleLarge)
        val existing=data?.check
        Text(if(existing?.value!=null)"저장된 예시 기록 · revision ${existing.revision}" else if(existing!=null)"삭제된 테스트 날짜 · 재등록은 후속" else "미저장",modifier=Modifier.testTag("health_check_status"))
        DemoNumber("테스트 체중 kg",weight,{weight=it},"health_weight",decimal=true)
        DemoNumber("수면 분",sleep,{sleep=it},"health_sleep")
        DemoNumber("수분 ml",water,{water=it},"health_water")
        DemoNumber("컨디션 1~5",condition,{condition=it},"health_condition")
        Button(onClick={
            val expected=existing?.revision?:0
            val parsed=runCatching{
                fun optional(v:String)=if(v.isBlank())null else v.toInt()
                val grams=if(weight.isBlank())null else weight.toBigDecimal().movePointRight(3).intValueExact()
                DailyCheckIn(demoDate,"Asia/Seoul",grams,optional(sleep),optional(condition),optional(water))
            }
            if(parsed.isFailure){error=true;message="숫자 형식 및 단위를 확인하세요."}
            else {val v=parsed.getOrThrow();execute("예시 상태 저장 완료"){it.saveCheckIn(demoAccess,expected,v)}}
        },enabled=!busy&&(existing==null||existing.value!=null),modifier=Modifier.fillMaxWidth().heightIn(min=48.dp).testTag("health_save_check")){Text("테스트 상태 저장")}
        if(existing?.value!=null)OutlinedButton(onClick={confirmDelete="checkin"},enabled=!busy,modifier=Modifier.fillMaxWidth().testTag("health_delete_check")){Text("예시 상태 삭제")}
        HorizontalDivider()
        Text("끼니 기록",style=MaterialTheme.typography.titleLarge)
        Text("음식명은 합성 예시로 고정됩니다. 영양 값은 수동 입력입니다.")
        MealType.entries.forEach { mealType ->
            val label=when(mealType){MealType.BREAKFAST->"아침";MealType.LUNCH->"점심";MealType.DINNER->"저녁";MealType.SNACK->"간식"}
            Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){RadioButton(type==mealType,{type=mealType});Text(label)}
        }
        DemoNumber("테스트 음식 분량 g",amount,{amount=it},"health_amount")
        DemoNumber("테스트 열량 kcal (선택)",kcal,{kcal=it},"health_kcal")
        Button(onClick={
            val parsed=runCatching{
                MealRecord.create(demoDate,"Asia/Seoul",type,"Synthetic meal",if(amount.isBlank())null else amount.toInt())
                    .copy(nutrition=if(kcal.isBlank())null else NutritionEntry(Nutrients(energyKcal=kcal.toInt()),NutritionSource.USER_ENTERED))
            }
            if(parsed.isFailure){error=true;message="식단 입력값을 확인하세요."}
            else{val v=parsed.getOrThrow();execute("예시 식단 저장 완료"){it.saveMeal(demoAccess,0,v)}}
        },enabled=!busy,modifier=Modifier.fillMaxWidth().heightIn(min=48.dp).testTag("health_save_meal")){Text("테스트 식단 추가")}
        val meals=data?.meals.orEmpty()
        val summary=HealthSummary.meals(meals)
        Text("예시 식단 ${summary.count}건 · 입력 열량 ${summary.kcalTotal?.let{"${it} kcal"}?:"미입력"} · 표본 ${summary.kcalSamples}건",modifier=Modifier.testTag("health_summary"))
        meals.forEach{meal->
            HorizontalDivider()
            Text("가상 식단 · "+meal.type.name+" · "+(meal.nutrition?.effective?.energyKcal?.let{"$it kcal"}?:"미입력"))
            OutlinedButton(onClick={confirmDelete=meal.id},enabled=!busy){Text("이 식단 삭제")}
        }
        OutlinedButton(onClick={execute("로컬 DB 재조회 완료"){}},enabled=!busy,modifier=Modifier.fillMaxWidth().testTag("health_reload")){Text("저장 기록 다시 불러오기")}
        OutlinedButton(onClick=onClose,enabled=!busy,modifier=Modifier.fillMaxWidth().heightIn(min=48.dp).testTag("health_close")){Text("닫기")}
    }
    confirmDelete?.let { id->
        AlertDialog(onDismissRequest={confirmDelete=null},title={Text("예시 기록 삭제")},text={Text("선택한 합성 기록을 삭제합니다.")},
            confirmButton={TextButton(onClick={
                confirmDelete=null
                if(id=="checkin"){val revision=existingRevision(data?.check);execute("예시 상태 삭제 완료"){it.deleteCheckIn(demoAccess,demoDate,revision)}}
                else execute("예시 식단 삭제 완료"){r->r.meal(demoAccess,id)?.let{r.deleteMeal(demoAccess,id,it.revision)}}
            },modifier=Modifier.testTag("health_confirm_delete")){Text("삭제")}},
            dismissButton={TextButton(onClick={confirmDelete=null}){Text("취소")}})
    }
}
private fun existingRevision(value:Versioned<DailyCheckIn>?)=requireNotNull(value).revision
@Composable private fun DemoNumber(label:String,value:String,onChange:(String)->Unit,tag:String,decimal:Boolean=false){
    OutlinedTextField(value,{onChange(it.take(10))},singleLine=true,label={Text(label)},keyboardOptions=KeyboardOptions(keyboardType=if(decimal)KeyboardType.Decimal else KeyboardType.Number),modifier=Modifier.fillMaxWidth().testTag(tag))
}
