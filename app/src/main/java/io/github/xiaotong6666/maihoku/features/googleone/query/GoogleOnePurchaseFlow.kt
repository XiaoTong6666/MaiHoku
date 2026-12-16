package io.github.xiaotong6666.maihoku.features.googleone.query

import com.android.billingclient.api.BillingClient
import com.android.billingclient.api.Purchase

/** Tracks Billing checkout and purchase states. */
internal class GoogleOnePurchaseFlow {
    enum class State { IDLE, CHECKOUT_OPENED, RECONCILING, PENDING, PURCHASED_UNVERIFIED, CANCELED, DISCONNECTED, API_FAILED, UNKNOWN }

    data class ObservedPurchase(val products: Set<String>, val state: Int)

    var state = State.IDLE
        private set
    private var expected = emptySet<String>()

    @Synchronized fun launched(products: Collection<String>, responseCode: Int): State {
        expected = products.toSet()
        state = when (responseCode) {
            BillingClient.BillingResponseCode.OK -> State.CHECKOUT_OPENED
            BillingClient.BillingResponseCode.USER_CANCELED -> State.CANCELED
            BillingClient.BillingResponseCode.SERVICE_DISCONNECTED -> State.DISCONNECTED
            else -> State.API_FAILED
        }
        return state
    }

    @Synchronized fun callback(responseCode: Int, purchases: List<ObservedPurchase>): State {
        if (state == State.IDLE) return state
        state = when (responseCode) {
            BillingClient.BillingResponseCode.OK -> observed(purchases)
            BillingClient.BillingResponseCode.USER_CANCELED -> State.CANCELED
            BillingClient.BillingResponseCode.SERVICE_DISCONNECTED -> State.DISCONNECTED
            else -> State.API_FAILED
        }
        return state
    }

    @Synchronized fun beginReconciliation(): State {
        if (state != State.IDLE) state = State.RECONCILING
        return state
    }

    @Synchronized fun reconciled(responseCode: Int, purchases: List<ObservedPurchase>): State {
        if (state == State.IDLE) return state
        state = when (responseCode) {
            BillingClient.BillingResponseCode.OK -> observed(purchases)
            BillingClient.BillingResponseCode.SERVICE_DISCONNECTED -> State.DISCONNECTED
            else -> State.UNKNOWN
        }
        return state
    }

    @Synchronized fun disconnected(): State {
        if (state != State.IDLE) state = State.DISCONNECTED
        return state
    }

    private fun observed(purchases: List<ObservedPurchase>): State {
        val matching = purchases.filter { purchase -> purchase.products.any { it in expected } }
        return when {
            matching.any { it.state == Purchase.PurchaseState.PURCHASED } -> State.PURCHASED_UNVERIFIED
            matching.any { it.state == Purchase.PurchaseState.PENDING } -> State.PENDING
            else -> State.UNKNOWN
        }
    }
}
