package io.github.xiaotong6666.maihoku.features.googleone.billing

import android.app.Activity
import com.android.billingclient.api.BillingClient
import com.android.billingclient.api.BillingFlowParams
import com.android.billingclient.api.BillingResult
import com.android.billingclient.api.ProductDetails
import com.android.billingclient.api.Purchase
import io.github.xiaotong6666.maihoku.features.googleone.query.GoogleOneProductDetailsQuery
import io.github.xiaotong6666.maihoku.MaiHokuLog as Log

/** Revalidates a Plan A stage before checkout. No UI, persistence, or automatic purchase. */
internal class GoogleOnePlanACheckout(
    private val billing: BillingClient,
    private val plan: GoogleOneItemPlan.Plan,
    private val previous: Purchase?,
    private val selected: Map<String, GoogleOneOffer>,
    private val isCurrent: () -> Boolean,
    private val queryPurchases: ((List<Purchase>) -> Unit) -> Unit,
    private val onFailure: (Failure) -> Unit,
    private val onReady: (Ready) -> Unit,
) {
    sealed interface Failure {
        data object PurchaseChanged : Failure
        data class OfferRefresh(val code: Int, val message: String) : Failure
        data object ProductUnavailable : Failure
        data object TermsChanged : Failure
        data class QueryException(val name: String) : Failure
    }

    data class Ready(
        val previous: Purchase?,
        val products: Map<String, ProductDetails>,
        val offers: Map<String, GoogleOneOffer>,
    )

    sealed interface PurchaseCheck {
        data class Ready(val purchase: Purchase?) : PurchaseCheck
        data object Changed : PurchaseCheck
    }

    fun start() = queryPurchases(::onPurchases)

    private fun onPurchases(purchases: List<Purchase>) {
        if (!isCurrent()) return
        when (val checked = verifyPurchases(plan, previous, purchases)) {
            is PurchaseCheck.Ready -> queryOffers(checked.purchase)
            PurchaseCheck.Changed -> onFailure(Failure.PurchaseChanged)
        }
    }

    private fun queryOffers(fresh: Purchase?) {
        GoogleOneProductDetailsQuery.fetch(billing, plan.entries.map { it.productId }, isCurrent) { result ->
            when (result) {
                is GoogleOneProductDetailsQuery.Result.Failed ->
                    onFailure(Failure.OfferRefresh(result.code, result.message))

                is GoogleOneProductDetailsQuery.Result.Threw -> {
                    Log.w("GoogleOnePlanACheckout", "Plan stage refresh failed", result.error)
                    onFailure(Failure.QueryException(result.error.javaClass.simpleName))
                }

                is GoogleOneProductDetailsQuery.Result.Success -> acceptOffers(fresh, result.products)
            }
        }
    }

    private fun acceptOffers(fresh: Purchase?, products: Map<String, ProductDetails>) {
        if (!products.keys.containsAll(plan.newProducts)) {
            onFailure(Failure.ProductUnavailable)
            return
        }
        val offers = selected.mapValues { (sku, old) ->
            products[sku]?.subscriptionOfferDetails?.firstOrNull {
                it.basePlanId == old.details.basePlanId && it.offerId == old.details.offerId
            }?.let { GoogleOneOffer.from(products.getValue(sku), it) }
        }
        if (offers.values.any { it == null } || selected.any { (sku, old) ->
                offers[sku]?.let { !old.hasSameTerms(it) } ?: true
            }
        ) {
            onFailure(Failure.TermsChanged)
            return
        }
        onReady(Ready(fresh, products, offers.mapValues { it.value!! }))
    }

    companion object {
        private const val GOOGLE_ONE_PACKAGE = "com.google.android.apps.subscriptions.red"

        /** Independently testable Play-only purchase selection, not a server-side entitlement check. */
        fun verifyPurchases(plan: GoogleOneItemPlan.Plan, previous: Purchase?, purchases: List<Purchase>): PurchaseCheck {
            val appPurchases = purchases.filter { it.packageName == GOOGLE_ONE_PACKAGE }
            val relevant = appPurchases.filter { it.purchaseState == Purchase.PurchaseState.PURCHASED }
            if (!PlanAPurchaseSourceGate.allPlayPurchasesSettled(appPurchases.size, relevant.size)) {
                return PurchaseCheck.Changed
            }
            if (previous == null) {
                if (relevant.isNotEmpty()) return PurchaseCheck.Changed
                return PurchaseCheck.Ready(null)
            }
            val match = relevant.singleOrNull {
                it.isAutoRenewing && GoogleOneReplacementPolicy.isSameActiveSubscription(previous, it)
            }
            if (match == null || relevant.size != 1 || match.products.toSet() != plan.oldProducts) {
                return PurchaseCheck.Changed
            }
            return PurchaseCheck.Ready(match)
        }

        /** Build parameters only from the freshly validated product and offer snapshots. */
        fun launch(billing: BillingClient, activity: Activity, plan: GoogleOneItemPlan.Plan, ready: Ready): BillingResult {
            val items = plan.entries.map { entry ->
                BillingFlowParams.ProductDetailsParams.newBuilder()
                    .setProductDetails(ready.products.getValue(entry.productId))
                    .apply {
                        if (entry.requiresOffer) setOfferToken(ready.offers.getValue(entry.productId).details.offerToken)
                        if (entry.oldProductId != null && entry.mode != null) {
                            setSubscriptionProductReplacementParams(
                                BillingFlowParams.ProductDetailsParams.SubscriptionProductReplacementParams.newBuilder()
                                    .setOldProductId(entry.oldProductId).setReplacementMode(entry.mode).build(),
                            )
                        }
                    }.build()
            }
            val builder = BillingFlowParams.newBuilder().setProductDetailsParamsList(items)
            ready.previous?.let { purchase ->
                builder.setSubscriptionUpdateParams(
                    BillingFlowParams.SubscriptionUpdateParams.newBuilder()
                        .setOldPurchaseToken(purchase.purchaseToken).build(),
                )
            }
            return billing.launchBillingFlow(activity, builder.build())
        }
    }
}
