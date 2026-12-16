package io.github.xiaotong6666.maihoku.features.billing

import io.github.xiaotong6666.maihoku.MaiHokuLog

/** Billing event diagnostics. */
internal object BillingDiagnostics {
    fun event(component: String, stage: String, detail: String = "") {
        val suffix = if (detail.isEmpty()) "" else " " + detail
        MaiHokuLog.i("BillingTrace", component + "/" + stage + suffix)
    }

    fun failure(component: String, stage: String, cause: Throwable) {
        // Play exception messages may contain sensitive details.
        MaiHokuLog.w("BillingTrace", component + "/" + stage + " error=" + cause.javaClass.simpleName)
    }
}
