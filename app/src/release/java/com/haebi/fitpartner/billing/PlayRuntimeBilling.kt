package com.haebi.fitpartner.billing

import android.app.Activity
import android.content.Context
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import com.android.billingclient.api.*
import com.haebi.fitpartner.BuildConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume
import java.util.concurrent.atomic.AtomicBoolean

/** Release candidate only; never persists tokens, launches automatically, or grants local access. */
internal class PlayRuntimeBilling(private val context:Context,private val remote:RuntimeBillingClient,
    private val currentUid:()->String?):RuntimeBillingGateway{
    private data class Offer(val price:MonthlyPrice,val details:ProductDetails,val token:String)
    private fun enabled()=BuildConfig.FP_PLAY_BILLING_ENABLED&&BuildConfig.FP_RUNTIME_ENABLED&&
        !BuildConfig.DEBUG&&context.packageName=="com.haebi.fitpartner"
    private fun same(uid:String)=enabled()&&currentUid()==uid
    private fun matches(config:ReviewedBillingConfig)=config.packageName==context.packageName&&
        config.productId==BuildConfig.FP_BILLING_PRODUCT_ID&&config.basePlanId==BuildConfig.FP_BILLING_BASE_PLAN_ID
    private fun client(updates:CompletableDeferred<Int>)=BillingClient.newBuilder(context.applicationContext)
        .setListener{result,_->updates.complete(result.responseCode)}
        .enablePendingPurchases(PendingPurchasesParams.newBuilder().enableOneTimeProducts().build())
        .build()
    private suspend fun connect(client:BillingClient):Boolean=withTimeoutOrNull(15000){
        suspendCancellableCoroutine<Boolean>{c->
            val done=AtomicBoolean(false)
            fun finish(ok:Boolean){if(done.compareAndSet(false,true)&&c.isActive)c.resume(ok)}
            client.startConnection(object:BillingClientStateListener{
                override fun onBillingServiceDisconnected(){finish(false)}
                override fun onBillingSetupFinished(result:BillingResult){finish(result.responseCode==BillingClient.BillingResponseCode.OK)}
            })
        }
    }==true
    private suspend fun offer(client:BillingClient,config:ReviewedBillingConfig):Offer?=withTimeoutOrNull(15000){
        suspendCancellableCoroutine<Offer?>{c->
            val params=QueryProductDetailsParams.newBuilder().setProductList(listOf(
                QueryProductDetailsParams.Product.newBuilder().setProductId(config.productId)
                    .setProductType(BillingClient.ProductType.SUBS).build())).build()
            client.queryProductDetailsAsync(params){result,details->
                if(!c.isActive)return@queryProductDetailsAsync
                val selected=if(result.responseCode!=BillingClient.BillingResponseCode.OK)null else runCatching{
                    val item=details.productDetailsList.single{it.productId==config.productId}
                    val candidates=item.subscriptionOfferDetails.orEmpty()
                    val offers=candidates.map{o->SubscriptionOffer(item.productId,o.basePlanId,o.offerId,
                        o.pricingPhases.pricingPhaseList.map{phase->PricePhase(phase.formattedPrice,phase.priceCurrencyCode,phase.priceAmountMicros,
                            phase.billingPeriod,phase.recurrenceMode==ProductDetails.RecurrenceMode.INFINITE_RECURRING)})}
                    val price=requireNotNull(OfferSelection.monthly(offers,config.productId,config.basePlanId))
                    val o=candidates.single{it.basePlanId==config.basePlanId&&it.offerId==null}
                    require(o.offerToken.isNotBlank())
                    Offer(price,item,o.offerToken)
                }.getOrNull()
                c.resume(selected)
            }
        }
    }
    private suspend fun purchases(client:BillingClient):List<Purchase>?=withTimeoutOrNull(15000){
        suspendCancellableCoroutine<List<Purchase>?>{c->
            val params=QueryPurchasesParams.newBuilder().setProductType(BillingClient.ProductType.SUBS).build()
            client.queryPurchasesAsync(params){r,items->
                if(c.isActive)c.resume(items.takeIf{r.responseCode==BillingClient.BillingResponseCode.OK})
            }
        }
    }
    private suspend fun verifyOwned(client:BillingClient,config:ReviewedBillingConfig,uid:String,stillCurrent:()->Boolean):BillingOutcome{
        if(!same(uid)||!stillCurrent())return BillingOutcome.NOT_ALLOWED
        val items=purchases(client)?:return BillingOutcome.UNAVAILABLE
        val matching=items.filter{config.productId in it.products}
        if(matching.isEmpty())return BillingOutcome.NO_PURCHASE
        val purchase=matching.singleOrNull()?:return BillingOutcome.ACCOUNT_MISMATCH
        if(purchase.products!=listOf(config.productId)||purchase.accountIdentifiers?.obfuscatedAccountId!=config.accountDigest)
            return BillingOutcome.ACCOUNT_MISMATCH
        if(purchase.purchaseState==Purchase.PurchaseState.PENDING)return BillingOutcome.PENDING
        if(purchase.purchaseState!=Purchase.PurchaseState.PURCHASED)return BillingOutcome.RECHECK
        if(!same(uid)||!stillCurrent())return BillingOutcome.NOT_ALLOWED
        return remote.refresh(uid,purchase.purchaseToken)
    }
    override suspend fun offer(uid:String):BillingOfferView?=withContext(Dispatchers.Main.immediate){
        if(!same(uid))return@withContext null
        val config=remote.config(uid)
        if(!matches(config)||!same(uid))return@withContext null
        val client=client(CompletableDeferred())
        try{
            if(!connect(client))return@withContext null
            offer(client,config)?.let{if(same(uid))BillingOfferView(it.price,config.purchaseAllowed)else null}
        }finally{client.endConnection()}
    }
    override suspend fun restore(uid:String,stillCurrent:()->Boolean):BillingOutcome=withContext(Dispatchers.Main.immediate){
        if(!same(uid)||!stillCurrent())return@withContext BillingOutcome.NOT_ALLOWED
        val config=remote.config(uid)
        if(!matches(config)||!same(uid)||!stillCurrent())return@withContext BillingOutcome.NOT_ALLOWED
        val client=client(CompletableDeferred())
        try{
            if(!connect(client))return@withContext BillingOutcome.UNAVAILABLE
            verifyOwned(client,config,uid,stillCurrent)
        }finally{client.endConnection()}
    }
    override suspend fun purchase(activity:Activity,uid:String,expected:MonthlyPrice,stillCurrent:()->Boolean):BillingOutcome=withContext(Dispatchers.Main.immediate){
        if(!same(uid)||!stillCurrent())return@withContext BillingOutcome.NOT_ALLOWED
        val config=remote.config(uid)
        if(!matches(config)||!config.purchaseAllowed||!same(uid)||!stillCurrent())return@withContext BillingOutcome.NOT_ALLOWED
        val updates=CompletableDeferred<Int>()
        val client=client(updates)
        try{
            if(!connect(client))return@withContext BillingOutcome.UNAVAILABLE
            val owned=purchases(client)?:return@withContext BillingOutcome.UNAVAILABLE
            if(owned.any{config.productId in it.products})return@withContext BillingOutcome.OWNED
            val offer=offer(client,config)?:return@withContext BillingOutcome.UNAVAILABLE
            if(offer.price!=expected)return@withContext BillingOutcome.PRICE_CHANGED
            // Refresh the server-side gate immediately before presenting the Play purchase dialog.
            val fresh=remote.config(uid)
            if(!matches(fresh)||fresh.accountDigest!=config.accountDigest||!fresh.purchaseAllowed||!same(uid)||!stillCurrent()||
                activity.isFinishing||activity.isDestroyed||(activity as? LifecycleOwner)?.lifecycle?.currentState!=Lifecycle.State.RESUMED||
                !BuildConfig.FP_PLAY_BILLING_ENABLED||!config.purchaseAllowed)return@withContext BillingOutcome.NOT_ALLOWED
            val params=BillingFlowParams.newBuilder().setProductDetailsParamsList(listOf(
                BillingFlowParams.ProductDetailsParams.newBuilder().setProductDetails(offer.details).setOfferToken(offer.token).build()))
                .setObfuscatedAccountId(config.accountDigest).setIsOfferPersonalized(false).build()
            val launch=client.launchBillingFlow(activity,params)
            fun outcome(code:Int)=when(code){
                BillingClient.BillingResponseCode.USER_CANCELED->BillingOutcome.CANCELED
                BillingClient.BillingResponseCode.ITEM_ALREADY_OWNED->BillingOutcome.OWNED
                else->BillingOutcome.RECHECK
            }
            if(launch.responseCode!=BillingClient.BillingResponseCode.OK)return@withContext outcome(launch.responseCode)
            val result=withTimeoutOrNull(180000){updates.await()}?:return@withContext BillingOutcome.RECHECK
            if(result!=BillingClient.BillingResponseCode.OK)return@withContext outcome(result)
            // Callback is only a hint: query the current Play-owned purchase and verify on the server.
            verifyOwned(client,config,uid,stillCurrent).let{if(it==BillingOutcome.NO_PURCHASE)BillingOutcome.RECHECK else it}
        }finally{client.endConnection()}
    }
}
