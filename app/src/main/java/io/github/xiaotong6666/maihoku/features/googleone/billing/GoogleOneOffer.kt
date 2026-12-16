package io.github.xiaotong6666.maihoku.features.googleone.billing

import android.app.Activity
import com.android.billingclient.api.ProductDetails
import io.github.xiaotong6666.maihoku.R
import io.github.xiaotong6666.maihoku.features.googleone.catalog.GoogleOneSkuCatalog
import io.github.xiaotong6666.maihoku.features.googleone.query.GoogleOneQueryReport
import io.github.xiaotong6666.maihoku.hook.ModuleResources

/** A Play-provided offer snapshot, not proof of eligibility or a reusable checkout token. */
internal data class GoogleOneOffer(
    val product: ProductDetails,
    val details: ProductDetails.SubscriptionOfferDetails,
    val phases: List<OfferPhase>,
) {
    val isFreeTrial: Boolean get() = OfferPricing.hasFreeFirstPhase(phases)

    fun label(activity: Activity): String {
        val freeMonths = OfferPricing.freeMonths(phases)
        val freeDays = OfferPricing.freeDays(phases)
        val tag = when {
            freeMonths > 0 -> ModuleResources.quantityText(activity, R.plurals.googleone_offer_free_months, freeMonths, freeMonths)

            freeDays > 0 -> ModuleResources.quantityText(activity, R.plurals.googleone_offer_free_days, freeDays, freeDays)

            isFreeTrial -> ModuleResources.text(activity, R.string.googleone_offer_free)

            phases.firstOrNull()?.formattedPrice?.isNotBlank() == true ->
                ModuleResources.text(activity, R.string.googleone_offer_paid_price, phases.first().formattedPrice)

            else -> ModuleResources.text(activity, R.string.googleone_offer_paid)
        }
        return ModuleResources.text(
            activity,
            R.string.googleone_offer_row,
            product.productId,
            details.offerId ?: details.basePlanId,
            tag,
        )
    }

    fun toReportOffer(): GoogleOneQueryReport.Offer = GoogleOneQueryReport.Offer(
        sku = product.productId,
        basePlanId = details.basePlanId,
        offerId = details.offerId,
        productTitle = product.title,
        family = GoogleOneSkuCatalog.family(product.productId),
        source = GoogleOneSkuCatalog.source(product.productId).name,
        phases = phases.map {
            GoogleOneQueryReport.Phase(
                price = it.formattedPrice,
                micros = it.amountMicros,
                period = it.billingPeriod,
                cycles = it.billingCycles,
                currencyCode = it.currencyCode,
            )
        },
    )

    fun hasSameTerms(other: GoogleOneOffer): Boolean = product.productId == other.product.productId &&
        details.basePlanId == other.details.basePlanId && details.offerId == other.details.offerId &&
        phases == other.phases

    companion object {
        fun from(product: ProductDetails, details: ProductDetails.SubscriptionOfferDetails) = GoogleOneOffer(
            product,
            details,
            details.pricingPhases.pricingPhaseList.map { phase ->
                OfferPhase(
                    phase.priceAmountMicros,
                    phase.formattedPrice,
                    phase.billingPeriod,
                    phase.billingCycleCount,
                    phase.priceCurrencyCode,
                )
            },
        )
    }
}
