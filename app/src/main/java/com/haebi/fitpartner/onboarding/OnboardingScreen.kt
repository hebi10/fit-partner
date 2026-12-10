package com.haebi.fitpartner.onboarding

import androidx.activity.compose.BackHandler
import com.haebi.fitpartner.photos.AuthenticatedPhotoEntry
import com.haebi.fitpartner.community.AuthenticatedCommunityEntry
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle

private val equipment = linkedMapOf(
    "dumbbell" to "덤벨", "barbell" to "바벨", "bench" to "평벤치", "adjustable_bench" to "조절 벤치",
    "rack" to "랙", "cable" to "케이블", "leg_press_machine" to "레그 프레스",
    "chest_press_machine" to "체스트 프레스", "lat_pulldown_machine" to "랫풀다운",
    "row_machine" to "로우 머신", "shoulder_press_machine" to "숄더 프레스",
    "treadmill" to "트레드밀", "stationary_bike" to "고정식 자전거", "band" to "밴드",
    "stable_platform" to "안정된 발판", "stable_chair" to "안정된 의자", "stable_support" to "지지대"
)
private val restrictions = mapOf(Restriction.SHOULDER to "어깨", Restriction.ELBOW to "팔꿈치",
    Restriction.WRIST to "손목", Restriction.HIP to "고관절", Restriction.KNEE to "무릎",
    Restriction.ANKLE to "발목", Restriction.LOWER_BACK to "허리")
private val goalNames = mapOf(Goal.FAT_LOSS to "체지방 감량", Goal.MUSCLE_GAIN to "근육량 증가", Goal.FITNESS to "체력 증진")

@Composable
fun OnboardingScreen(model: OnboardingViewModel, onPreview: (() -> Unit)? = null) {
    val state by model.state.collectAsStateWithLifecycle()
    val stage = state.stage
    val draft = state.draft
    BackHandler(stage != OnboardingStage.WELCOME || state.busy) { model.back() }
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).imePadding(), contentAlignment = Alignment.TopCenter) {
            Column(
                Modifier.widthIn(max=600.dp).fillMaxWidth().verticalScroll(rememberScrollState()).padding(20.dp),
                verticalArrangement=Arrangement.spacedBy(16.dp)
            ) {
                Text("Fit Partner", style=MaterialTheme.typography.labelLarge)
                if(stage != OnboardingStage.WELCOME) {
                    TextButton(onClick=model::back, enabled=!state.busy) { Text("이전") }
                    LinearProgressIndicator(progress={stage.ordinal/5f}, modifier=Modifier.fillMaxWidth())
                }
                val title=when(stage) {
                    OnboardingStage.WELCOME -> "24시간 AI 퍼스널 트레이너"
                    OnboardingStage.AUTH_REQUIRED -> "로그인"
                    OnboardingStage.CONSENT -> "나이 및 이용 동의"
                    OnboardingStage.BASIC_PROFILE -> "기본 정보와 운동 목표"
                    OnboardingStage.TRAINING_PROFILE -> "운동 환경 설정"
                    OnboardingStage.REVIEW -> "맞춤 플랜 정보 확인"
                }
                Text(title,style=MaterialTheme.typography.headlineMedium,modifier=Modifier.semantics{heading()}.testTag("onboarding_"+stage.name.lowercase()))
                when(stage) {
                    OnboardingStage.WELCOME -> {
                        Text("운동 계획, 음성 코칭, 식단·운동 기록과 AI 보고서를 한곳에서 관리할 수 있습니다.")
                        Text("7일 자체 무료 체험 예정 · 결제수단 등록 및 자동 결제 없음. 유료 구독 월 9,900원 목표.")
                        Text("AI 안내는 일반 운동 정보이며 의학적 진단이나 실제 자세 측정을 대신하지 않습니다.")
                        MainButton("시작하기","onboarding_begin",model::next)
                        onPreview?.let { OutlinedButton(onClick=it,modifier=Modifier.fillMaxWidth().heightIn(min=48.dp).testTag("shell_preview")) { Text("개발용 5탭 화면 둘러보기") } }
                    }
                    OnboardingStage.AUTH_REQUIRED -> LoginFields(model,state)
                    OnboardingStage.CONSENT -> {
                        if(model.productionMode) {
                            val uri=LocalUriHandler.current
                            Text("필수 약관과 개인정보 처리 안내를 확인해 주세요. 선택 동의를 거절해도 AI 외의 기능을 사용할 수 있습니다.")
                            model.termsUrl?.let { url -> TextButton(onClick={runCatching{uri.openUri(url)}}){Text("서비스 이용약관 보기")} }
                            model.privacyUrl?.let { url -> TextButton(onClick={runCatching{uri.openUri(url)}}){Text("개인정보처리방침 보기")} }
                            Text("선택 동의의 변경은 프로필 저장 후 서버에 반영됩니다.")
                        } else Text("개발용 동의 화면입니다. 정식 약관과 개인정보처리방침은 출시 전 확정합니다.")
                        val c=draft.consent
                        CheckRow("만 18세 이상 (필수)",c.adultConfirmed,{ model.consent(c.copy(adultConfirmed=it)) },"adult")
                        CheckRow("서비스 이용약관 (필수)",c.termsAccepted,{ model.consent(c.copy(termsAccepted=it)) },"terms")
                        CheckRow("개인정보 처리 안내 (필수)",c.privacyAccepted,{ model.consent(c.copy(privacyAccepted=it)) },"privacy")
                        Text("건강정보는 맞춤 운동 계획에 필요한 범위만 처리합니다. 외부 AI 전달은 별도 동의를 받으며 거절해도 체험이나 결제가 시작되지 않습니다.")
                        CheckRow("건강정보 처리 (선택)",c.healthDataAccepted,{ model.consent(c.copy(healthDataAccepted=it)) },"health")
                        CheckRow("외부 AI 처리 (선택)",c.externalAiAccepted,{ model.consent(c.copy(externalAiAccepted=it)) },"ai")
                        MainButton("다음","onboarding_next",model::next)
                    }
                    OnboardingStage.BASIC_PROFILE -> {
                        val b=draft.basic
                        if(draft.consent.healthDataAccepted) {
                            OutlinedTextField(b.heightCm,{ if(it.length<=7)model.basic(b.copy(heightCm=it)) },label={Text("키 (cm, 선택)")},singleLine=true,keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Decimal),modifier=Modifier.fillMaxWidth().testTag("height"))
                            OutlinedTextField(b.weightKg,{ if(it.length<=7)model.basic(b.copy(weightKg=it)) },label={Text("체중 (kg, 선택)")},singleLine=true,keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Decimal),modifier=Modifier.fillMaxWidth().testTag("weight"))
                        } else Text("건강정보 동의를 하지 않아 신체 측정 입력을 건너뜁니다.")
                        Text("운동 목표",style=MaterialTheme.typography.titleMedium)
                        Goal.entries.forEach { g -> RadioRow(goalNames.getValue(g),b.goal==g,{model.basic(b.copy(goal=g))},"goal_"+g.wire) }
                        MainButton("다음","onboarding_next",model::next)
                    }
                    OnboardingStage.TRAINING_PROFILE -> {
                        val t=draft.training
                        Text("운동 경험",style=MaterialTheme.typography.titleMedium)
                        Experience.entries.forEach { e -> RadioRow(if(e==Experience.BEGINNER)"초급" else "중급",t.experience==e,{model.training(t.copy(experience=e))},"experience_"+e.wire) }
                        Text("주간 운동일",style=MaterialTheme.typography.titleMedium)
                        listOf(3,4).forEach { d -> RadioRow("주 ${d}일",t.weeklyDays==d,{model.training(t.copy(weeklyDays=d))},"days_"+d) }
                        Text("이용 가능한 장비",style=MaterialTheme.typography.titleMedium)
                        Text("장비가 없으면 선택하지 않고 확인하세요.")
                        equipment.forEach { (id,name) -> CheckRow(name,id in t.equipmentIds,{ selected -> model.training(t.copy(equipmentIds=if(selected)t.equipmentIds+id else t.equipmentIds-id,equipmentConfirmed=false)) },"equipment_"+id) }
                        CheckRow("장비 목록 확인",t.equipmentConfirmed,{model.training(t.copy(equipmentConfirmed=it))},"equipment_confirm")
                        if(draft.consent.healthDataAccepted) {
                            Text("주의가 필요한 부위",style=MaterialTheme.typography.titleMedium)
                            restrictions.forEach { (r,name) -> CheckRow(name,r in t.restrictions,{ selected -> model.training(t.copy(restrictions=if(selected)t.restrictions+r else t.restrictions-r,restrictionsConfirmed=false)) },"restriction_"+r.wire) }
                        } else Text("건강정보 동의가 없어 제한 부위 입력을 받지 않습니다.")
                        CheckRow("제한 입력 여부 확인",t.restrictionsConfirmed,{model.training(t.copy(restrictionsConfirmed=it))},"restrictions_confirm")
                        MainButton("검토하기","onboarding_next",model::next)
                    }
                    OnboardingStage.REVIEW -> {
                        Text("목표: "+(draft.basic.goal?.let { goalNames[it] } ?: "미입력"))
                        Text("주간 운동: "+draft.training.weeklyDays+"일")
                        Text("입력한 장비: "+draft.training.equipmentIds.size+"개")
                        Text(if(draft.consent.accessMode()==AccessMode.AI_ELIGIBLE) "AI 동의 입력 확인 · 서버 검증 전" else "AI 이용 제한 · 선택 동의 거절")
                        Text(if(model.productionMode) "프로필과 동의 상태를 서버에 저장합니다. 프로필 저장만으로 체험이나 결제가 시작되지 않습니다." else "현재 개발 단계에서는 정보가 서버에 저장되거나 무료 체험이 시작되지 않습니다. 실제 플랜 저장 성공 이후에만 체험이 시작됩니다.")
                        MainButton(if(model.productionMode)"프로필 저장" else "입력 검증","onboarding_review_submit",model::review,!state.busy)
                        if(state.reviewed&&!model.productionMode) Text("입력 검증 완료 · 서버 연결 준비 중",modifier=Modifier.testTag("onboarding_reviewed"))
                        state.fixturePhotoOwner?.let{owner->AuthenticatedPhotoEntry(owner)}
                        if(!model.productionMode&&state.reviewed&&state.draft.consent.adultConfirmed&&state.draft.consent.termsAccepted)
                            AuthenticatedCommunityEntry(model::demoCommunityToken)
                    }
                }
                if(state.saving) { CircularProgressIndicator();Text("서버 저장 및 조회 중") }
                if(state.serverError) {
                    Text("서버 연결 또는 저장 상태를 확인할 수 없습니다. 저장된 정보를 다시 확인해 주세요.",color=MaterialTheme.colorScheme.error,modifier=Modifier.testTag("profile_server_error"))
                    if(model.productionMode&&stage.ordinal>=OnboardingStage.CONSENT.ordinal) {
                        OutlinedButton(onClick=model::reloadRemote,enabled=!state.busy,modifier=Modifier.fillMaxWidth().heightIn(min=48.dp).testTag("profile_reload")){Text("서버 정보 다시 불러오기")}
                    }
                }
                if(state.issues.isNotEmpty()) {
                    Text(state.issues.joinToString("\n") { issueText(it) },color=MaterialTheme.colorScheme.error,modifier=Modifier.testTag("onboarding_errors"))
                }
                if(stage.ordinal>=OnboardingStage.CONSENT.ordinal) {
                    OutlinedButton(onClick=model::signOut,enabled=!state.busy,modifier=Modifier.fillMaxWidth().heightIn(min=48.dp)) { Text("로그아웃") }
                }
            }
        }
    }
}

@Composable private fun LoginFields(model:OnboardingViewModel,state:OnboardingUiState) {
    var email by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    Text(when {
        !model.authAvailable -> "정식 인증 설정이 아직 연결되지 않았습니다."
        model.productionMode -> "이메일과 비밀번호로 로그인합니다."
        else -> "개발용 Firebase 인증입니다. example.invalid 주소와 테스트용 비밀번호만 사용하세요. 실제 개인정보를 입력하지 마세요."
    })
    OutlinedTextField(email,{email=it.take(254)},label={Text("이메일")},singleLine=true,enabled=model.authAvailable&&!state.busy,keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Email),modifier=Modifier.fillMaxWidth().testTag("auth_email"))
    OutlinedTextField(password,{password=it.take(128)},label={Text("비밀번호")},singleLine=true,visualTransformation=PasswordVisualTransformation(),enabled=model.authAvailable&&!state.busy,keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Password),modifier=Modifier.fillMaxWidth().testTag("auth_password"))
    val enabled=model.authAvailable&&!state.busy&&email.isNotBlank()&&password.length>=8
    MainButton("로그인","auth_login",{val secret=password;password="";model.authenticate(email,secret,false)},enabled)
    OutlinedButton(onClick={val secret=password;password="";model.authenticate(email,secret,true)},enabled=enabled,modifier=Modifier.fillMaxWidth().heightIn(min=48.dp).testTag("auth_register")){Text(if(model.productionMode)"계정 만들기" else "테스트 계정 만들기")}
    if(state.authenticating) CircularProgressIndicator()
    if(state.authError) Text(if(model.productionMode)"로그인 또는 서버 확인에 실패했습니다. 계정과 연결 상태를 확인해 주세요." else "인증에 실패했습니다. 테스트 계정 또는 개발 서버 연결을 확인해 주세요.",color=MaterialTheme.colorScheme.error,modifier=Modifier.testTag("auth_error"))
}
@Composable private fun MainButton(label:String,tag:String,action:()->Unit,enabled:Boolean=true){
    Button(onClick=action,enabled=enabled,modifier=Modifier.fillMaxWidth().heightIn(min=48.dp).testTag(tag)){Text(label)}
}
@Composable private fun CheckRow(label:String,value:Boolean,onChange:(Boolean)->Unit,tag:String){
    Row(Modifier.fillMaxWidth().heightIn(min=48.dp).toggleable(value=value,role=Role.Checkbox,onValueChange=onChange).testTag(tag),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)){
        Checkbox(value,null);Text(label)
    }
}
@Composable private fun RadioRow(label:String,value:Boolean,onClick:()->Unit,tag:String){
    Row(Modifier.fillMaxWidth().heightIn(min=48.dp).selectable(value,role=Role.RadioButton,onClick=onClick).testTag(tag),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)){
        RadioButton(value,null);Text(label)
    }
}
private fun issueText(issue:ValidationIssue):String=when(issue){
    ValidationIssue.AGE_REQUIRED -> "만 18세 이상인지 확인해 주세요."
    ValidationIssue.TERMS_REQUIRED -> "이용약관을 확인해 주세요."
    ValidationIssue.PRIVACY_REQUIRED -> "개인정보 처리 안내를 확인해 주세요."
    ValidationIssue.HEALTH_CONSENT_REQUIRED -> "건강정보 동의 상태를 확인해 주세요."
    ValidationIssue.INVALID_HEIGHT -> "키를 유효한 cm 값으로 입력하거나 비워 주세요."
    ValidationIssue.INVALID_WEIGHT -> "체중을 유효한 kg 값으로 입력하거나 비워 주세요."
    ValidationIssue.GOAL_REQUIRED -> "운동 목표를 선택해 주세요."
    ValidationIssue.EXPERIENCE_REQUIRED -> "운동 경험을 선택해 주세요."
    ValidationIssue.INVALID_VISIT_DAYS -> "주 3일 또는 4일을 선택해 주세요."
    ValidationIssue.EQUIPMENT_UNCONFIRMED,ValidationIssue.INVALID_EQUIPMENT -> "장비 목록을 확인해 주세요."
    ValidationIssue.RESTRICTIONS_UNCONFIRMED -> "제한 입력 여부를 확인해 주세요."
    ValidationIssue.INVALID_TIMEZONE -> "시간대 설정을 확인해 주세요."
}
