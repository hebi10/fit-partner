package com.haebi.fitpartner.billing

data class PricePhase(
    val formattedPrice:String,val currencyCode:String,val priceMicros:Long,
    val billingPeriod:String,val infiniteRecurring:Boolean
)
data class SubscriptionOffer(val productId:String,val basePlanId:String,val offerId:String?,val phases:List<PricePhase>)
data class MonthlyPrice(val formatted:String,val currencyCode:String,val micros:Long)
object OfferSelection {
    /** Own free trial is separate from Play. Select only an unambiguous paid monthly base plan. */
    fun monthly(offers:List<SubscriptionOffer>,product:String,basePlan:String):MonthlyPrice?{
        if(product.isBlank()||basePlan.isBlank())return null
        val matches=offers.filter{it.productId==product&&it.basePlanId==basePlan&&it.offerId==null}
        if(matches.size!=1)return null
        val phase=matches.single().phases.singleOrNull()?:return null
        if(!phase.infiniteRecurring||phase.billingPeriod!="P1M"||phase.priceMicros<=0||
            !phase.currencyCode.matches(Regex("[A-Z]{3}"))||phase.formattedPrice.isBlank()||
            phase.formattedPrice.length>80||phase.formattedPrice.any{it.isISOControl()})return null
        return MonthlyPrice(phase.formattedPrice,phase.currencyCode,phase.priceMicros)
    }
}

sealed interface CatalogState{
    data object NotConfigured:CatalogState
    data object Idle:CatalogState
    data object Loading:CatalogState
    data object Unavailable:CatalogState
    data class Price(val price:MonthlyPrice):CatalogState
}
