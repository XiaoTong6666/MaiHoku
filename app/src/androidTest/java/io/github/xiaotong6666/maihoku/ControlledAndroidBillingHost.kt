package io.github.xiaotong6666.maihoku

import com.android.billingclient.api.BillingClient
import com.android.billingclient.api.BillingResult
import com.android.billingclient.api.Purchase
import com.android.billingclient.api.PurchasesResponseListener

/** Test-APK-only Billing host. No Google One or Play Billing service is contacted. */
class ControlledAndroidBillingHost : PurchasesResponseListener {
    @JvmField var branch = "NOT_CALLED"

    @JvmField var calls = 0

    @JvmField var callbackOnMain = false

    override fun onQueryPurchasesResponse(result: BillingResult, purchases: List<Purchase>) {
        calls++
        callbackOnMain = android.os.Looper.myLooper() == android.os.Looper.getMainLooper()
        if (result.responseCode != BillingClient.BillingResponseCode.OK) {
            branch = "QUERY_FAILED"
            return
        }
        val purchase = purchases.singleOrNull()
        if (purchase == null) {
            branch = "EMPTY"
            return
        }
        if (purchase.purchaseToken == "test-throw") error("Controlled host exception")
        branch = when (purchase.purchaseState) {
            Purchase.PurchaseState.PURCHASED -> "PURCHASED"
            Purchase.PurchaseState.PENDING -> "PENDING"
            else -> "OTHER"
        }
    }
}
