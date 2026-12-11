package com.haebi.fitpartner.billing

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.haebi.fitpartner.records.RuntimeRecordAccess
import com.haebi.fitpartner.runtime.RuntimeAccountStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

private fun Context.activity():Activity?{
    var c=this
    while(c is ContextWrapper){
        if(c is Activity)return c
        val base=c.baseContext
        if(base===c)return null
        c=base
    }
    return c as? Activity
}
internal fun canBuy(account:RuntimeAccountStatus,offer:BillingOfferView?):Boolean=
    account.registered&&account.aiConsent&&"billingRefresh" in account.features&&"billingPurchase" in account.features&&
        account.serviceState in setOf("trial_expired","expired","revoked","pending_canceled")&&offer?.purchaseAllowed==true
private fun outcomeText(result:BillingOutcome)=when(result){
    BillingOutcome.VERIFIED->"Google Play 구매를 서버에서 검증했습니다. 최신 서비스 상태를 확인합니다."
    BillingOutcome.PENDING->"결제 처리 중입니다. 완료 후 구매 복원을 이용해 주세요."
    BillingOutcome.ACK_REQUIRED->"구매 확인이 아직 끝나지 않았습니다. 구매 복원으로 다시 확인해 주세요."
    BillingOutcome.CANCELED->"구매를 취소했습니다."
    BillingOutcome.NO_PURCHASE->"이 Google Play 계정에서 복원할 구매를 찾지 못했습니다. 구매 계정을 확인하세요."
    BillingOutcome.OWNED->"이미 보유한 상품이 있습니다. 새 결제 대신 구매 복원을 이용하세요."
    BillingOutcome.PRICE_CHANGED->"Play 가격이 변경되었습니다. 상품 정보를 다시 조회해 주세요."
    BillingOutcome.NOT_ALLOWED->"계정 또는 구매 이용 조건을 다시 확인해 주세요."
    BillingOutcome.ACCOUNT_MISMATCH->"구매와 연결된 앱 계정을 확인해 주세요. 다른 계정의 구매는 복원하지 않습니다."
    BillingOutcome.UNAVAILABLE->"Google Play 정보를 가져오지 못했습니다. 나중에 다시 확인해 주세요."
    BillingOutcome.RECHECK->"구매 상태를 확정하지 못했습니다. 새 결제 대신 구매 복원으로 확인하세요."
}

@Composable internal fun RuntimeBillingControls(account:RuntimeAccountStatus,access:RuntimeRecordAccess,
    gateway:RuntimeBillingGateway,outerBusy:Boolean,onRefresh:()->Unit){
    val context=LocalContext.current
    val activity=context.activity()
    val scope=rememberCoroutineScope()
    var offer by remember{mutableStateOf<BillingOfferView?>(null)}
    var working by remember{mutableStateOf(false)}
    var confirm by remember{mutableStateOf(false)}
    var notice by remember{mutableStateOf("")}
    val locked=outerBusy||working
    val latestAccess by rememberUpdatedState(access)
    val latestAccount by rememberUpdatedState(account)
    val latestBusy by rememberUpdatedState(outerBusy)
    val latestRefresh by rememberUpdatedState(onRefresh)
    fun same()=latestAccess.uid==access.uid&&latestAccess.currentUid()==access.uid&&
        latestAccount.registered&&"billingRefresh" in latestAccount.features&&!latestBusy
    fun runOperation(action:suspend ()->BillingOutcome){
        if(working||!same())return
        working=true;notice="";confirm=false
        scope.launch{
            try{
                val result=action()
                if(same()){
                    notice=outcomeText(result)
                    // The account projection, never the local Billing result, controls entitlements.
                    if(result in setOf(BillingOutcome.VERIFIED,BillingOutcome.ACK_REQUIRED,BillingOutcome.RECHECK,
                            BillingOutcome.PENDING))latestRefresh()
                    if(result==BillingOutcome.PRICE_CHANGED)offer=null
                }
            }catch(e:CancellationException){throw e}
            catch(_:Exception){notice="결제 상태를 확인하지 못했습니다. 새 구매 대신 구매 복원으로 확인하세요."}
            finally{working=false}
        }
    }
    HorizontalDivider()
    Text("월간 구독",style=MaterialTheme.typography.titleLarge)
    Text("7일 자체 무료 체험은 자동 결제로 전환되지 않습니다. 유료 구독은 Play에서 직접 확인하고 시작합니다.")
    if("billingRefresh" !in account.features){
        Text("결제 검증 서버가 아직 활성화되지 않았습니다.",modifier=Modifier.testTag("runtime_billing_disabled"))
        return
    }
    val selected=offer
    if(selected==null)Text("Google Play에서 현재 상품 가격을 확인해 주세요.")
    else Text(selected.price.formatted+" / 월",style=MaterialTheme.typography.headlineSmall,modifier=Modifier.testTag("runtime_billing_price"))
    Text("구독은 해지하지 않으면 자동 갱신될 수 있습니다. 최종 가격·갱신 조건은 Google Play 결제 화면에서 확인하세요.")
    OutlinedButton(onClick={
        if(working||!same())return@OutlinedButton
        working=true;offer=null;confirm=false;notice=""
        scope.launch{
            try{val value=gateway.offer(access.uid);if(same()){offer=value;if(value==null)notice="등록된 월간 상품 정보를 확인하지 못했습니다."}}
            catch(e:CancellationException){throw e}
            catch(_:Exception){notice="상품 정보를 가져오지 못했습니다."}
            finally{working=false}
        }
    },enabled=!locked,modifier=Modifier.fillMaxWidth().heightIn(min=48.dp).testTag("runtime_billing_offer")){Text("Play 상품 정보 조회")}
    if(account.serviceState in setOf("trial_not_started","trial_active"))Text("무료 체험이 종료된 뒤 직접 구독할 수 있습니다.")
    if(!account.aiConsent)Text("새 구독 구매에는 AI 서비스 동의가 필요합니다. 기존 구매 복원은 별도로 이용할 수 있습니다.")
    Button(onClick={if(canBuy(account,offer)&&same())confirm=true},
        enabled=!locked&&activity!=null&&canBuy(account,selected),
        modifier=Modifier.fillMaxWidth().heightIn(min=48.dp).testTag("runtime_billing_buy")){Text("월간 구독 구매")}
    if(confirm&&selected!=null&&activity!=null)AlertDialog(onDismissRequest={confirm=false},
        title={Text("Google Play 구독 구매")},
        text={Text(selected.price.formatted+" / 월. 자동 갱신될 수 있으며 Google Play에서 해지할 수 있습니다. 최종 결제 여부는 Play 화면에서 직접 선택하세요.")},
        confirmButton={TextButton(onClick={
            if(!locked&&canBuy(latestAccount,selected)&&same()){
                runOperation{gateway.purchase(activity,access.uid,selected.price){same()}}
            }else confirm=false
        },enabled=!locked,modifier=Modifier.testTag("runtime_billing_confirm")){Text("Play 결제 화면 열기")}},
        dismissButton={TextButton(onClick={confirm=false}){Text("취소")}})
    OutlinedButton(onClick={runOperation{gateway.restore(access.uid){same()}}},
        enabled=!locked,modifier=Modifier.fillMaxWidth().heightIn(min=48.dp).testTag("runtime_billing_restore")){Text("구매 복원·권한 확인")}
    OutlinedButton(onClick={
        try{context.startActivity(Intent(Intent.ACTION_VIEW,Uri.parse("https://play.google.com/store/account/subscriptions")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))}
        catch(_:Exception){notice="Google Play에서 직접 구독을 관리해 주세요."}
    },enabled=!locked,modifier=Modifier.fillMaxWidth().heightIn(min=48.dp).testTag("runtime_billing_manage")){Text("Google Play 구독 관리")}
    if(working)LinearProgressIndicator(Modifier.fillMaxWidth())
    if(notice.isNotBlank())Text(notice,modifier=Modifier.testTag("runtime_billing_notice"))
    Text("구매 확인 전 AI 이용 권한을 활성화하지 않습니다. 구독 만료 후에도 기존 로컬 기록을 열람하거나 삭제할 수 있습니다.",style=MaterialTheme.typography.bodySmall)
}
