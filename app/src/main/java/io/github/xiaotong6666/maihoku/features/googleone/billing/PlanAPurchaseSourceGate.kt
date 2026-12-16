package io.github.xiaotong6666.maihoku.features.googleone.billing

/** Play Billing reports Play purchases, not Google One membership from every channel. */
internal object PlanAPurchaseSourceGate {
    fun allPlayPurchasesSettled(allCount: Int, purchasedCount: Int) = allCount == purchasedCount

    fun needsExternalSourceCheck(playPurchases: Int) = playPurchases == 0

    /** Acknowledgment is session-only and cannot be construed as entitlement verification. */
    fun canPrepare(playPurchases: Int, manuallyConfirmedNoOtherMembership: Boolean) = playPurchases > 0 || manuallyConfirmedNoOtherMembership
}
