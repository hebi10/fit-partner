package com.haebi.fitpartner.billing
import org.junit.Assert.*
import org.junit.Test

class OfferSelectionTest{
    private val valid=PricePhase("₩9,900","KRW",9_900_000_000L,"P1M",true)
    private val offer=SubscriptionOffer("fixture-monthly","monthly",null,listOf(valid))
    @Test fun usesPlayLocalizedPriceNotTargetPrice(){
        val euro=valid.copy(formattedPrice="€8,49",currencyCode="EUR",priceMicros=8_490_000L)
        assertEquals("€8,49",OfferSelection.monthly(listOf(offer.copy(phases=listOf(euro))),offer.productId,offer.basePlanId)?.formatted)
    }
    @Test fun wrongProductAndAmbiguousOfferRejected(){
        assertNull(OfferSelection.monthly(listOf(offer),"other","monthly"))
        assertNull(OfferSelection.monthly(listOf(offer,offer),offer.productId,offer.basePlanId))
        assertNull(OfferSelection.monthly(listOf(offer.copy(offerId="promo")),offer.productId,offer.basePlanId))
    }
    @Test fun freeTrialFinitePhaseAnnualAndMalformedPriceRejected(){
        for(p in listOf(valid.copy(priceMicros=0),valid.copy(billingPeriod="P1Y"),valid.copy(infiniteRecurring=false),valid.copy(formattedPrice=""),valid.copy(currencyCode="unknown"))){
            assertNull(OfferSelection.monthly(listOf(offer.copy(phases=listOf(p))),offer.productId,offer.basePlanId))
        }
        assertNull(OfferSelection.monthly(listOf(offer.copy(phases=listOf(valid.copy(priceMicros=0),valid))),offer.productId,offer.basePlanId))
    }
}
