package io.github.xiaotong6666.maihoku.features.billing

import com.android.billingclient.api.BillingClient

/** Preserve the existing retry budget, but treat PBL 9 NETWORK_ERROR as transient too. */
internal object BillingQueryRetryPolicy {
    fun retryable(code: Int): Boolean = code == BillingClient.BillingResponseCode.SERVICE_TIMEOUT ||
        code == BillingClient.BillingResponseCode.SERVICE_UNAVAILABLE ||
        code == BillingClient.BillingResponseCode.SERVICE_DISCONNECTED ||
        code == BillingClient.BillingResponseCode.NETWORK_ERROR ||
        code == BillingClient.BillingResponseCode.ERROR

    fun retry(code: Int, retriesUsed: Int, maxRetries: Int): Boolean = retriesUsed < maxRetries && retryable(code)
}
