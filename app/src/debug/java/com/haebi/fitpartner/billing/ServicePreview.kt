package com.haebi.fitpartner.billing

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
import com.haebi.fitpartner.BuildConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable fun ServicePreviewEntry(){
    val context=LocalContext.current.applicationContext
    val reader=remember{PlayCatalogReader(context)}
    val configured=BuildConfig.FP_BILLING_PRODUCT_ID.isNotBlank()&&BuildConfig.FP_BILLING_BASE_PLAN_ID.isNotBlank()
    var open by remember{mutableStateOf(false)}
    OutlinedButton(onClick={open=true},modifier=Modifier.fillMaxWidth().heightIn(min=48.dp).testTag("billing_open")){Text("서비스·결제 정보 테스트")}
    if(open)Dialog(onDismissRequest={open=false},properties=DialogProperties(usePlatformDefaultWidth=false)){
        Surface(Modifier.fillMaxSize()){
            ServicePreviewContent(configured,onClose={open=false}){reader.read(BuildConfig.FP_BILLING_PRODUCT_ID,BuildConfig.FP_BILLING_BASE_PLAN_ID)}
        }
    }
}

@Composable internal fun ServicePreviewContent(configured:Boolean,onClose:()->Unit,readPrice:suspend ()->CatalogState){
    var state by remember(configured){mutableStateOf<CatalogState>(if(configured)CatalogState.Idle else CatalogState.NotConfigured)}
    val scope=rememberCoroutineScope()
    Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement=Arrangement.spacedBy(14.dp)){
        Text("서비스 이용",style=MaterialTheme.typography.headlineMedium)
        Text("개발용 결제 정보 화면 · 실제 구매 및 권한 활성화 없음.")
        HorizontalDivider()
        Text("7일 무료 체험",style=MaterialTheme.typography.titleLarge)
        Text("최초 맞춤 계획 저장 성공부터 168시간. 결제수단 등록 및 자동 결제가 없는 자체 체험입니다.")
        Text("체험을 시작하지 않았습니다. 서버 권한 확인 연결이 필요합니다.",modifier=Modifier.testTag("trial_unverified"))
        Button(onClick={},enabled=false,modifier=Modifier.fillMaxWidth().heightIn(min=48.dp)){Text("무료 체험 시작 준비 중")}
        HorizontalDivider()
        Text("월간 구독",style=MaterialTheme.typography.titleLarge)
        Text("기획 가격 월 9,900원 · 실제 Play 상품 가격이 아닙니다.")
        when(val s=state){
            CatalogState.NotConfigured->Text("Play 상품 및 기본 요금제가 아직 등록·확인되지 않았습니다.",modifier=Modifier.testTag("billing_not_configured"))
            CatalogState.Idle->Text("Play 상품 정보를 조회해 주세요.")
            CatalogState.Loading->{CircularProgressIndicator();Text("상품 조회 중")}
            CatalogState.Unavailable->Text("Play 상품 정보를 가져올 수 없습니다. 상품 등록과 테스트 환경을 확인해 주세요.",color=MaterialTheme.colorScheme.error,modifier=Modifier.testTag("billing_unavailable"))
            is CatalogState.Price->Text("Google Play 조회 가격: ${s.price.formatted} / 월",style=MaterialTheme.typography.headlineSmall,modifier=Modifier.testTag("billing_local_price"))
        }
        OutlinedButton(onClick={
            state=CatalogState.Loading
            scope.launch{
                state=try{readPrice()}catch(e:CancellationException){throw e}catch(_:Exception){CatalogState.Unavailable}
            }
        },enabled=configured&&state!=CatalogState.Loading,modifier=Modifier.fillMaxWidth().heightIn(min=48.dp).testTag("billing_lookup")){Text("Play 상품 정보 조회")}
        Text("유료 구독은 구매 동의 후 자동 갱신될 수 있습니다. 관리·해지는 Google Play에서 제공될 예정입니다.")
        Button(onClick={},enabled=false,modifier=Modifier.fillMaxWidth().heightIn(min=48.dp).testTag("billing_purchase")){Text("구독 구매 준비 중")}
        OutlinedButton(onClick={},enabled=false,modifier=Modifier.fillMaxWidth().heightIn(min=48.dp).testTag("billing_restore")){Text("구매 복원 준비 중")}
        Text("결제 확인 전 AI 이용 권한을 부여하지 않습니다. 만료 후에도 기존 기록 열람과 삭제는 유지하는 정책입니다.")
        OutlinedButton(onClick=onClose,modifier=Modifier.fillMaxWidth().heightIn(min=48.dp)){Text("닫기")}
    }
}
