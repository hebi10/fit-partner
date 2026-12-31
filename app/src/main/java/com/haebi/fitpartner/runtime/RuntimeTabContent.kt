package com.haebi.fitpartner.runtime

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.haebi.fitpartner.navigation.AppTab
import com.haebi.fitpartner.billing.RuntimeBillingGateway
import com.haebi.fitpartner.billing.RuntimeBillingControls
import com.haebi.fitpartner.photos.RuntimePhotoClient
import com.haebi.fitpartner.photos.RuntimePhotoControls
import com.haebi.fitpartner.community.RuntimeCommunityClient
import com.haebi.fitpartner.community.RuntimeCommunityControls
import com.haebi.fitpartner.community.RuntimeChallengeControls
import com.haebi.fitpartner.community.RuntimeModerationControls
import com.haebi.fitpartner.records.RuntimeRecordExportControls
import com.haebi.fitpartner.records.RuntimeRecordAccess
import com.haebi.fitpartner.records.RuntimeRecordControls
import com.haebi.fitpartner.records.RuntimeRecordSyncClient
import com.haebi.fitpartner.records.RuntimeRecordSyncControls
import com.haebi.fitpartner.onboarding.Goal
import com.haebi.fitpartner.onboarding.OnboardingDraft
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

data class RuntimeHome(val profile:OnboardingDraft,val account:RuntimeAccountStatus,val recordAccess:RuntimeRecordAccess?=null,val planClient:RuntimePlanClient?=null,val nutritionClient:RuntimeNutritionClient?=null,val billing:RuntimeBillingGateway?=null,val photos:RuntimePhotoClient?=null,val community:RuntimeCommunityClient?=null,val offline:Boolean=false,val sync:RuntimeRecordSyncClient?=null)

private fun stateText(state:String)=when(state){
    "profile_required"->"프로필 등록 필요"
    "consent_required"->"AI 선택 동의 필요"
    "trial_not_started"->"무료 체험 미시작"
    "trial_active"->"무료 체험 이용 중"
    "trial_expired"->"무료 체험 만료"
    "paid_active"->"구독 이용 중"
    "paid_grace"->"결제 유예 기간"
    "paid_canceled"->"구독 해지 예약 · 유효기간 내 이용 가능"
    "pending"->"구매 처리 중"
    "paused"->"구독 일시중지"
    "hold"->"결제 보류"
    "expired"->"구독 만료"
    "pending_canceled"->"구매 취소"
    "revoked"->"구독 권한 철회"
    "acknowledgement_required"->"구매 확인 필요"
    else->"서버 결제 재확인 필요"
}

@Composable fun RuntimeTabContent(tab:AppTab,home:RuntimeHome,modifier:Modifier=Modifier,
    onEdit:()->Unit,onRefresh:()->Unit,onLogout:()->Unit,busy:Boolean,error:Boolean){
    val profile=home.profile;val account=home.account
    Column(modifier.testTag("runtime_screen_"+tab.key).verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement=Arrangement.spacedBy(14.dp)){
        Text("Fit Partner",style=MaterialTheme.typography.labelLarge)
        Text(when(tab){AppTab.STATUS->"나의 상태";AppTab.WORKOUT->"운동";AppTab.COMMUNITY->"사진·소통";AppTab.SERVICE->"서비스";AppTab.SETTINGS->"설정"},style=MaterialTheme.typography.headlineMedium)
        HorizontalDivider()
        if(home.offline)Text("오프라인 기록 모드 · 이전에 확인된 계정의 로컬 데이터만 이용합니다. AI·결제·공개 기능은 중지됩니다.",
            color=MaterialTheme.colorScheme.error,modifier=Modifier.testTag("runtime_offline"))
        when(tab){
            AppTab.STATUS->{
                Text("저장된 프로필",style=MaterialTheme.typography.titleLarge)
                Text("목표: "+when(profile.basic.goal){Goal.FAT_LOSS->"체지방 감량";Goal.MUSCLE_GAIN->"근육량 증가";Goal.FITNESS->"체력 증진";null->"미입력"})
                if(profile.consent.healthDataAccepted){
                    Text("키: "+profile.basic.heightCm.ifBlank{"미입력"}+if(profile.basic.heightCm.isNotBlank())" cm" else "")
                    Text("체중: "+profile.basic.weightKg.ifBlank{"미입력"}+if(profile.basic.weightKg.isNotBlank())" kg" else "")
                }
                Text("운동 계획: 주 "+profile.training.weeklyDays+"일")
                Text("신체·식단·운동 기록은 계정별로 이 기기에 암호화 저장됩니다. 서버 백업은 설정에서 별도 동의 후 이용할 수 있습니다.")
                home.recordAccess?.let { access->key(access.uid,account.profileRevision){
                    RuntimeRecordControls(tab,access,profile.timezone,profile.consent.healthDataAccepted,busy,
                        home.nutritionClient?.let{AiRecordAccess(it,account)})
                } }
                Button(onClick=onEdit,enabled=!busy&&!home.offline,modifier=Modifier.fillMaxWidth().heightIn(min=48.dp)){Text("프로필 수정")}
            }
            AppTab.WORKOUT->{
                Text("주 "+profile.training.weeklyDays+"일 운동 목표",style=MaterialTheme.typography.titleLarge)
                val access=home.recordAccess
                val client=home.planClient
                if(access!=null)key(access.uid,account.profileRevision){
                    RuntimePlanControls(home,access,client,busy,onRefresh)
                }else Text("운동 계획 서비스를 이용할 수 없습니다. 수동 운동 기록은 별도로 이용할 수 있습니다.")
                home.recordAccess?.let { RuntimeRecordControls(tab,it,profile.timezone,profile.consent.healthDataAccepted,busy) }
            }
            AppTab.COMMUNITY->{
                Text("비공개 사진·커뮤니티",style=MaterialTheme.typography.titleLarge)
                val client=home.photos
                val access=home.recordAccess
                if(client!=null&&access!=null)key(access.uid,account.profileRevision){
                    RuntimePhotoControls(account,access,client,home.nutritionClient,profile.timezone,busy,onRefresh)
                }else Text("비공개 사진 저장 서비스는 실제 서버 설정을 확인한 뒤 이용할 수 있습니다.")
                val community=home.community
                if(community!=null&&access!=null)key(access.uid,account.profileRevision){
                    RuntimeCommunityControls(account,access,community,client,busy,onRefresh)
                    RuntimeChallengeControls(account,access,community,busy,onRefresh)
                }else Text("커뮤니티는 서버 설정 및 공개 안전 검증이 완료된 뒤 이용할 수 있습니다.")
            }
            AppTab.SERVICE->{
                Text(stateText(account.serviceState),style=MaterialTheme.typography.titleLarge,modifier=Modifier.testTag("runtime_service_state"))
                account.expiresAt?.let{millis->
                    val formatted=DateTimeFormatter.ofPattern("yyyy.MM.dd HH:mm").withZone(ZoneId.of("Asia/Seoul")).format(Instant.ofEpochMilli(millis))
                    Text("서버 확인 유효기간: "+formatted+" (한국 시간)")
                }
                Text("7일 체험은 첫 맞춤 계획 저장 성공 이후 시작하며 자동 결제되지 않습니다.")
                val billing=home.billing
                val access=home.recordAccess
                if(billing!=null&&access!=null)key(access.uid,account.profileRevision){
                    RuntimeBillingControls(account,access,billing,busy,onRefresh)
                }else Text("월 9,900원은 기획 가격입니다. 실제 Google Play 상품과 결제 설정을 확인한 후 구매할 수 있습니다.")
            }
            AppTab.SETTINGS->{
                Text("내 계정",style=MaterialTheme.typography.titleLarge)
                Text("건강정보 처리: "+if(profile.consent.healthDataAccepted)"동의" else "미동의")
                Text("외부 AI 처리: "+if(profile.consent.externalAiAccepted)"동의" else "미동의")
                Text("사진 저장: "+if(account.photoConsent)"동의" else "미동의")
                Button(onClick=onEdit,enabled=!busy&&!home.offline,modifier=Modifier.fillMaxWidth().heightIn(min=48.dp).testTag("runtime_edit_profile")){Text("프로필·선택 동의 변경")}
                OutlinedButton(onClick=onLogout,enabled=!busy,modifier=Modifier.fillMaxWidth().heightIn(min=48.dp).testTag("runtime_logout")){Text("로그아웃")}
                home.recordAccess?.let { access -> key(access.uid) {
                    RuntimeRecordExportControls(access,busy)
                    RuntimeRecordControls(tab,access,profile.timezone,profile.consent.healthDataAccepted,busy)
                } }
                val moderation=home.community
                val access=home.recordAccess
                val sync=home.sync
                if(sync!=null&&access!=null)key(access.uid,account.profileRevision){
                    RuntimeRecordSyncControls(account,access,sync,busy,onRefresh)
                }
                if(moderation!=null&&access!=null&&"mediaPublication" in account.features)key(access.uid,account.profileRevision){
                    RuntimeModerationControls(account,access,moderation,busy)
                }
                Text("계정과 구독",style=MaterialTheme.typography.titleMedium)
                Text("서버 전체 데이터 내보내기와 계정 삭제는 아직 지원하지 않습니다. 기기 기록이나 서버 백업을 삭제해도 계정과 사진은 남습니다.")
                Text("기록 삭제로 구독이 해지되지는 않습니다. 구독은 Google Play의 정기 결제에서 별도로 관리하세요.")
            }
        }
        if(busy)LinearProgressIndicator(Modifier.fillMaxWidth())
        if(error)Text("서버 정보를 확인하지 못했습니다.",color=MaterialTheme.colorScheme.error)
        OutlinedButton(onClick=onRefresh,enabled=!busy,modifier=Modifier.fillMaxWidth().heightIn(min=48.dp).testTag("runtime_refresh")){Text("서버 정보 새로고침")}
        Text(if(home.offline)"이용 동의와 계정 상태를 다시 확인하려면 인터넷에 연결하세요." else "서버 확인 시점의 상태입니다. AI 사용·구매 권한은 각 요청에서 다시 검증합니다.",style=MaterialTheme.typography.bodySmall)
    }
}
