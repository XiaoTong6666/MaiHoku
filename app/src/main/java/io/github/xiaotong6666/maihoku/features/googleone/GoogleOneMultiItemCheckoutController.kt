package io.github.xiaotong6666.maihoku.features.googleone

import com.android.billingclient.api.BillingClient
import com.android.billingclient.api.BillingFlowParams
import com.android.billingclient.api.Purchase
import io.github.xiaotong6666.maihoku.R
import io.github.xiaotong6666.maihoku.features.googleone.billing.GoogleOneMultiCartPolicy
import io.github.xiaotong6666.maihoku.features.googleone.billing.GoogleOneOffer
import io.github.xiaotong6666.maihoku.features.googleone.query.GoogleOneProductDetailsQuery
import io.github.xiaotong6666.maihoku.MaiHokuLog as Log

/** Shared refresh/validate/launch path for all user-triggered multi-item checkout planners. */
internal class GoogleOneMultiItemCheckoutController(
    private val host: GoogleOneSessionAccess,
) {
    fun launch(
        id: Int,
        selected: List<GoogleOneOffer>,
        rules: GoogleOneMultiCartPolicy.Rules,
        stage: String,
    ) {
        if (!host.isCurrent(id)) return
        val billing = host.billing ?: return
        host.notice(R.string.googleone_refreshing_offer)
        GoogleOneProductDetailsQuery.fetch(
            billing,
            selected.map { it.product.productId },
            { host.isCurrent(id) },
        ) { result ->
            when (result) {
                is GoogleOneProductDetailsQuery.Result.Failed ->
                    host.failure(id, R.string.googleone_offer_refresh_failed, result.code, result.message)

                is GoogleOneProductDetailsQuery.Result.Threw -> {
                    Log.e(TAG, "Multi-item offer refresh failed", result.error)
                    host.failure(id, R.string.googleone_checkout_exception, result.error.javaClass.simpleName)
                }

                is GoogleOneProductDetailsQuery.Result.Success -> {
                    val current = selected.mapNotNull { old ->
                        val product = result.products[old.product.productId]
                        val offer = product?.subscriptionOfferDetails?.firstOrNull {
                            it.basePlanId == old.details.basePlanId && it.offerId == old.details.offerId
                        }
                        if (product == null || offer == null) null else GoogleOneOffer.from(product, offer)
                    }
                    if (current.size != selected.size ||
                        current.zip(selected).any { (new, old) -> !old.hasSameTerms(new) }
                    ) {
                        host.failure(id, R.string.googleone_multi_cart_refresh)
                        return@fetch
                    }
                    val issue = GoogleOneMultiCartPolicy.check(
                        current.map {
                            GoogleOneMultiCartPolicy.Item(
                                it.product.productId,
                                GoogleOneMultiCartPolicy.recurringPeriod(it.phases),
                                it.phases.size,
                            )
                        },
                        rules,
                    )
                    if (issue != null) {
                        host.failure(id, R.string.googleone_multi_cart_invalid, issue.name)
                        return@fetch
                    }
                    host.fetchPurchases(billing, id) { purchases ->
                        if (purchases.any {
                                it.packageName == GOOGLE_ONE_PACKAGE &&
                                    it.purchaseState == Purchase.PurchaseState.PURCHASED
                            }
                        ) {
                            host.failure(id, R.string.googleone_multi_cart_existing)
                        } else {
                            launchCurrent(id, billing, current, stage)
                        }
                    }
                }
            }
        }
    }

    private fun launchCurrent(
        id: Int,
        billing: BillingClient,
        items: List<GoogleOneOffer>,
        stage: String,
    ) {
        host.onActivity(id) { activity ->
            if (!host.beginCheckout()) return@onActivity
            try {
                val params = items.map {
                    BillingFlowParams.ProductDetailsParams.newBuilder()
                        .setProductDetails(it.product)
                        .setOfferToken(it.details.offerToken)
                        .build()
                }
                val result = billing.launchBillingFlow(
                    activity,
                    BillingFlowParams.newBuilder().setProductDetailsParamsList(params).build(),
                )
                host.recordCheckoutLaunch(id, stage, result.responseCode, items.map { it.product.productId })
                if (result.responseCode != BillingClient.BillingResponseCode.OK) {
                    host.endCheckout()
                    host.failure(id, R.string.googleone_checkout_failed, result.responseCode, result.debugMessage)
                }
            } catch (error: Exception) {
                host.endCheckout()
                Log.e(TAG, "Multi-item checkout failed", error)
                host.failure(id, R.string.googleone_checkout_exception, error.javaClass.simpleName)
            }
        }
    }

    private companion object {
        const val TAG = "MaiHokuGoogleOne"
        const val GOOGLE_ONE_PACKAGE = "com.google.android.apps.subscriptions.red"
    }
}
