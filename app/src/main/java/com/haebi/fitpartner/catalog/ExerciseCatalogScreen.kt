package com.haebi.fitpartner.catalog

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext

private val muscleLabels = mapOf(
    "chest" to "가슴", "back" to "등", "shoulders" to "어깨", "biceps" to "이두",
    "triceps" to "삼두", "quadriceps" to "대퇴사두", "hamstrings" to "햄스트링",
    "glutes" to "둔근", "calves" to "종아리", "core" to "코어", "full_body" to "전신"
)
private val gearLabels = mapOf(
    "dumbbell" to "덤벨", "barbell" to "바벨", "bench" to "평벤치",
    "adjustable_bench" to "조절 벤치", "rack" to "랙", "cable" to "케이블",
    "chest_press_machine" to "체스트 프레스 머신", "lat_pulldown_machine" to "랫풀다운 머신",
    "leg_press_machine" to "레그 프레스 머신", "row_machine" to "로우 머신",
    "shoulder_press_machine" to "숄더 프레스 머신", "treadmill" to "트레드밀",
    "stationary_bike" to "고정식 자전거", "band" to "밴드", "stable_platform" to "발판",
    "stable_chair" to "의자", "stable_support" to "지지대", "pullup_bar" to "풀업 바",
    "pec_deck_machine" to "펙덱 머신", "neutral_handle" to "뉴트럴 손잡이",
    "assisted_pullup_machine" to "어시스트 풀업 머신", "cable_row_machine" to "케이블 로우 머신",
    "safe_anchor" to "밴드 고정점", "hip_thrust_machine" to "힙 쓰러스트 머신",
    "leg_extension_machine" to "레그 익스텐션 머신", "seated_leg_curl_machine" to "시티드 레그 컬 머신",
    "lying_leg_curl_machine" to "라잉 레그 컬 머신", "calf_raise_machine" to "카프 레이즈 머신",
    "rope_handle" to "로프 손잡이", "bar_handle" to "바 손잡이",
    "lateral_raise_machine" to "레터럴 레이즈 머신", "elliptical_machine" to "일립티컬"
)
private fun difficultyLabel(d: Difficulty) = when(d) {
    Difficulty.BEGINNER -> "초급"; Difficulty.INTERMEDIATE -> "중급"; Difficulty.ADVANCED -> "고급"
}
private fun ExercisePreview.description() = muscles.joinToString(", ") { muscleLabels[it] ?: it } + " · " + difficultyLabel(difficulty)
private fun ExercisePreview.gearText() = if(equipment.isEmpty()) "맨몸" else equipment.sorted().joinToString(", ") { gearLabels[it] ?: it }

@Composable
fun ExerciseCatalogScreen(onClose: () -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current.applicationContext
    var data by remember { mutableStateOf<ExerciseCatalog?>(null) }
    var failed by remember { mutableStateOf(false) }
    var reload by remember { mutableIntStateOf(0) }
    var query by rememberSaveable { mutableStateOf("") }
    var muscle by rememberSaveable { mutableStateOf<String?>(null) }
    var equipment by rememberSaveable { mutableStateOf<String?>(null) }
    var difficulty by rememberSaveable { mutableStateOf<String?>(null) }
    var selectedId by rememberSaveable { mutableStateOf<String?>(null) }
    LaunchedEffect(reload) {
        failed=false
        data=null
        try { data = withContext(Dispatchers.IO) { AndroidExerciseCatalogRepository(context).load() } }
        catch(e: CancellationException){ throw e }
        catch(_: Exception){ failed=true }
    }
    BackHandler { if(selectedId!=null) selectedId=null else onClose() }
    Column(modifier.padding(horizontal=16.dp).imePadding(),verticalArrangement=Arrangement.spacedBy(12.dp)) {
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
            TextButton(onClick={ if(selectedId!=null) selectedId=null else onClose() }, modifier=Modifier.testTag("catalog_back")) { Text("이전") }
            Text(if(selectedId==null) "운동 종목 검색" else "운동 상세", style=MaterialTheme.typography.titleLarge, modifier=Modifier.semantics { heading() })
        }
        val catalog=data
        if(catalog==null){
            if(failed) {
                Text("종목 정보를 불러오지 못했습니다.",color=MaterialTheme.colorScheme.error,modifier=Modifier.testTag("catalog_error"))
                Button(onClick={reload++},modifier=Modifier.heightIn(min=48.dp)){Text("다시 시도")}
            } else {
                CircularProgressIndicator(modifier=Modifier.testTag("catalog_loading"))
                Text("종목 정보를 불러오는 중입니다.")
            }
            return@Column
        }
        val all = remember(catalog) { catalog.search() }
        val selected = all.firstOrNull { it.id==selectedId }
        if(selected!=null){
            Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState()).testTag("catalog_detail"),verticalArrangement=Arrangement.spacedBy(16.dp)) {
                Text(selected.name,style=MaterialTheme.typography.headlineMedium,modifier=Modifier.semantics {heading()})
                HorizontalDivider()
                Text("운동 부위",style=MaterialTheme.typography.titleMedium)
                Text(selected.muscles.joinToString(", ") { muscleLabels[it] ?: it })
                Text("필요 장비",style=MaterialTheme.typography.titleMedium)
                Text(selected.gearText())
                Text("난이도",style=MaterialTheme.typography.titleMedium)
                Text(difficultyLabel(selected.difficulty))
                HorizontalDivider()
                Text(if(!selected.reviewed) "검수 대기 중인 운동입니다. 자세·호흡 안내, 대체 추천 및 루틴 적용은 제공하지 않습니다." else "개인 운동 환경과 안전 확인을 완료해야 운동 안내를 사용할 수 있습니다.",modifier=Modifier.testTag("catalog_guidance_locked"))
                OutlinedButton(onClick={},enabled=false,modifier=Modifier.fillMaxWidth().heightIn(min=48.dp)){Text("루틴 적용 준비 중")}
            }
        } else {
            val focusManager = LocalFocusManager.current
            val results=remember(catalog,query,muscle,equipment,difficulty){catalog.search(query,muscle,equipment,difficulty?.let{Difficulty.parse(it)})}
            LazyColumn(Modifier.weight(1f).fillMaxWidth().testTag("catalog_results"),
                verticalArrangement=Arrangement.spacedBy(8.dp), contentPadding=PaddingValues(bottom=16.dp)) {
                item {
                    if(!catalog.releaseReady) Text("개발용 운동 카탈로그입니다. 검수 전 종목은 실제 운동 안내·추천에 사용되지 않습니다.",style=MaterialTheme.typography.bodySmall,modifier=Modifier.testTag("catalog_draft_notice"))
                }
                item {
                    OutlinedTextField(query,{query=it.take(100)},singleLine=true,label={Text("운동 이름 (한글·영문)")},
                        keyboardOptions=KeyboardOptions(imeAction=ImeAction.Search),keyboardActions=KeyboardActions(onSearch={focusManager.clearFocus()}),
                        modifier=Modifier.fillMaxWidth().testTag("catalog_query"))
                }
                item { FilterMenu("부위",muscle,all.flatMap{it.muscles}.distinct().sorted().map{it to (muscleLabels[it]?:it)},{muscle=it},"catalog_muscle") }
                item { FilterMenu("장비",equipment,all.flatMap{it.equipment}.distinct().sorted().map{it to (gearLabels[it]?:it)},{equipment=it},"catalog_equipment") }
                item { FilterMenu("난이도",difficulty,Difficulty.entries.map{it.wire to difficultyLabel(it)},{difficulty=it},"catalog_difficulty") }
                item { Text("종목 ${results.size}개",style=MaterialTheme.typography.labelLarge,modifier=Modifier.testTag("catalog_count")) }
                if(results.isEmpty()) {
                    item {
                        Text("검색 결과가 없습니다.",modifier=Modifier.testTag("catalog_empty"))
                        TextButton(onClick={query="";muscle=null;equipment=null;difficulty=null}){Text("검색 초기화")}
                    }
                } else items(results,key={it.id}){ item ->
                    Column(Modifier.fillMaxWidth().clickable{focusManager.clearFocus();selectedId=item.id}.heightIn(min=64.dp).padding(vertical=12.dp).testTag("catalog_item_"+item.id),verticalArrangement=Arrangement.spacedBy(4.dp)){
                        Text(item.name,style=MaterialTheme.typography.titleMedium)
                        Text(item.description(),style=MaterialTheme.typography.bodySmall)
                        Text(item.gearText(),style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
                        if(!item.reviewed) Text("검수 대기",style=MaterialTheme.typography.labelSmall)
                    }
                    HorizontalDivider()
                }
            }
        }
    }
}

@Composable private fun FilterMenu(label:String,value:String?,choices:List<Pair<String,String>>,onSelect:(String?)->Unit,tag:String){
    var expanded by remember { mutableStateOf(false) }
    Box(Modifier.fillMaxWidth()){
        OutlinedButton(onClick={expanded=true},modifier=Modifier.fillMaxWidth().heightIn(min=48.dp).testTag(tag)){
            Text(label+" : "+(choices.firstOrNull{it.first==value}?.second?:"전체"))
        }
        DropdownMenu(expanded=expanded,onDismissRequest={expanded=false}){
            DropdownMenuItem(text={Text("전체")},onClick={onSelect(null);expanded=false})
            choices.forEach{(id,name)->DropdownMenuItem(text={Text(name)},onClick={onSelect(id);expanded=false},modifier=Modifier.testTag(tag+"_"+id))}
        }
    }
}
