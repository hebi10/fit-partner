package com.haebi.fitpartner.billing

import android.content.Context
import com.android.billingclient.api.BillingClient
import com.android.billingclient.api.BillingClientStateListener
import com.android.billingclient.api.BillingResult
import com.android.billingclient.api.PendingPurchasesParams
import com.android.billingclient.api.ProductDetails
import com.android.billingclient.api.QueryProductDetailsParams
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume
import java.util.concurrent.atomic.AtomicBoolean

/** Read-only SDK adapter. No purchase, restore token, acknowledgement or entitlement operation. */
internal class PlayCatalogReader(private val context:Context){
    suspend fun read(product:String,basePlan:String):CatalogState{
        if(!product.matches(Regex("[a-z0-9._]{1,100}"))||!basePlan.matches(Regex("[a-z0-9-]{1,63}")))
            return CatalogState.NotConfigured
        val client=BillingClient.newBuilder(context.applicationContext)
            .setListener { _, _ -> /* Never ingest purchase data in this development reader. */ }
            .enablePendingPurchases(PendingPurchasesParams.newBuilder().enableOneTimeProducts().build())
            .build()
        return try{
            withTimeoutOrNull(15_000){
                suspendCancellableCoroutine<CatalogState>{ continuation->
                    val finished=AtomicBoolean(false)
                    fun finish(value:CatalogState){if(finished.compareAndSet(false,true)&&continuation.isActive)continuation.resume(value)}
                    client.startConnection(object:BillingClientStateListener{
                        override fun onBillingServiceDisconnected(){finish(CatalogState.Unavailable)}
                        override fun onBillingSetupFinished(result:BillingResult){
                            if(!continuation.isActive)return
                            if(result.responseCode!=BillingClient.BillingResponseCode.OK){finish(CatalogState.Unavailable);return}
                            val query=QueryProductDetailsParams.newBuilder().setProductList(listOf(
                                QueryProductDetailsParams.Product.newBuilder().setProductId(product)
                                    .setProductType(BillingClient.ProductType.SUBS).build()
                            )).build()
                            try{
                                client.queryProductDetailsAsync(query){response,details->
                                    if(response.responseCode!=BillingClient.BillingResponseCode.OK){finish(CatalogState.Unavailable);return@queryProductDetailsAsync}
                                    val offers=details.productDetailsList.flatMap { item->
                                        item.subscriptionOfferDetails.orEmpty().map { offer->
                                            SubscriptionOffer(item.productId,offer.basePlanId,offer.offerId,offer.pricingPhases.pricingPhaseList.map { phase->
                                                PricePhase(phase.formattedPrice,phase.priceCurrencyCode,phase.priceAmountMicros,phase.billingPeriod,
                                                    phase.recurrenceMode==ProductDetails.RecurrenceMode.INFINITE_RECURRING)
                                            })
                                        }
                                    }
                                    finish(OfferSelection.monthly(offers,product,basePlan)?.let{CatalogState.Price(it)}?:CatalogState.Unavailable)
                                }
                            }catch(_:Exception){finish(CatalogState.Unavailable)}
                        }
                    })
                }
            }?:CatalogState.Unavailable
        }finally{client.endConnection()}
    }
}
