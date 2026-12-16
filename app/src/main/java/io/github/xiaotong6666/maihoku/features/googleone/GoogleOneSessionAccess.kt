package io.github.xiaotong6666.maihoku.features.googleone

import android.app.Activity
import com.android.billingclient.api.BillingClient
import com.android.billingclient.api.BillingFlowParams
import com.android.billingclient.api.Purchase
import io.github.xiaotong6666.maihoku.features.googleone.billing.GoogleOneOffer
import io.github.xiaotong6666.maihoku.features.googleone.billing.OfferPhase

/** Session-owned operations shared by the Google One UI and billing workflows. */
internal interface GoogleOneSessionAccess {
    val activity: Activity?
    val billing: BillingClient?
    fun isCurrent(id: Int): Boolean
    fun beginBillingSession(noticeId: Int, onReady: (BillingClient, Int) -> Unit)
    fun fetchPurchases(billing: BillingClient, id: Int, onSuccess: (List<Purchase>) -> Unit)
    fun onActivity(id: Int, action: (Activity) -> Unit)
    fun failure(id: Int, resourceId: Int, vararg arguments: Any)
    fun notice(resourceId: Int, vararg arguments: Any)
    fun describePhases(activity: Activity, phases: List<OfferPhase>): String
    fun openPlaySubscriptions(activity: Activity)
    fun showReport(activity: Activity)
    fun recordCheckoutLaunch(id: Int, stage: String, code: Int, products: Collection<String>)
    fun beginCheckout(): Boolean
    fun endCheckout()
    fun launchOfficialBilling(
        activity: Activity,
        id: Int,
        offer: GoogleOneOffer,
        oldPurchase: Purchase? = null,
        replacementMode: Int = BillingFlowParams.SubscriptionUpdateParams.ReplacementMode.CHARGE_FULL_PRICE,
        requireTimeExtensionCandidate: Boolean = false,
        onLaunchResult: ((Int) -> Unit)? = null,
    )
}
