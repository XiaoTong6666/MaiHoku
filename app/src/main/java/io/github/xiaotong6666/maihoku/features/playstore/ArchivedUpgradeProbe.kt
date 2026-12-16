package io.github.xiaotong6666.maihoku.features.playstore

/** The response taxonomy of g1probe_upgrade.py, using the Play checkout observer. */
internal object ArchivedUpgradeProbe {
    enum class Status { PULLED, REFUSED, ERROR, SILENT, NO_PRODUCT, NO_LAUNCH, AUTH_REQUIRED }

    fun classifyVisibleLabels(labels: List<String>): Status = fromSnapshot(PlayCheckoutSnapshot.analyze(labels))

    /** Classify a recognized page inside one manually opened observation window. */
    fun observationStatus(snapshot: PlayCheckoutSnapshot, labels: List<String>): String? {
        val visible = labels.joinToString(" ")
        if (snapshot.state == PlayCheckoutSnapshot.State.AUTH_REQUIRED) return "AUTH_REQUIRED"
        val refused = (
            ("无法更改" in visible || "无法变更" in visible) &&
                ("订阅" in visible || "套餐" in visible)
            ) ||
            Regex("(?i)(?:cannot|can't|unable to) change (?:your )?(?:subscription|plan)").containsMatchIn(visible)
        if (refused) return "REFUSED"
        if (fromSnapshot(snapshot) == Status.PULLED) return "PULLED"
        if (snapshot.state == PlayCheckoutSnapshot.State.ERROR) return "ERROR"
        return null
    }

    fun fromSnapshot(snapshot: PlayCheckoutSnapshot?): Status = when (snapshot?.state) {
        PlayCheckoutSnapshot.State.REFUSED -> Status.REFUSED

        PlayCheckoutSnapshot.State.ERROR -> Status.ERROR

        PlayCheckoutSnapshot.State.AUTH_REQUIRED -> Status.AUTH_REQUIRED

        PlayCheckoutSnapshot.State.CHECKOUT -> {
            val quote = snapshot.proration
            if (snapshot.subscribeButton ||
                (
                    quote != null &&
                        (quote.firstPriceCandidate != null || quote.recurringPrices.isNotEmpty()) &&
                        quote.startDates.isNotEmpty()
                    )
            ) {
                Status.PULLED
            } else {
                Status.SILENT
            }
        }

        else -> Status.SILENT
    }

    /** Classify Billing query and checkout observations. */
    fun fromQuery(productReturned: Boolean, checkoutResponseCode: Int?, snapshot: PlayCheckoutSnapshot?): Status = when {
        !productReturned -> Status.NO_PRODUCT
        checkoutResponseCode != null && checkoutResponseCode != 0 -> Status.NO_LAUNCH
        else -> fromSnapshot(snapshot)
    }
}
