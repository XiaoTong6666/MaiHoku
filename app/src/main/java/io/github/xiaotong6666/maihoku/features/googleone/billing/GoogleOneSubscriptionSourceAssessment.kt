package io.github.xiaotong6666.maihoku.features.googleone.billing

import com.android.billingclient.api.Purchase

/** Combines independent read-only signals without treating any one cache/UI signal as entitlement proof. */
internal object GoogleOneSubscriptionSourceAssessment {
    data class PurchaseFact(
        val products: List<String>,
        val state: Int,
        val acknowledged: Boolean,
    )

    enum class Kind {
        PLAY_VALID_PURCHASE,
        PLAY_NON_FINAL_PURCHASE,
        CACHE_ONLY,
        PAGE_MEMBERSHIP_ONLY,
        PAGE_AND_CACHE_UNVERIFIED,
        NOTHING_OBSERVED,
    }

    data class Result(
        val kind: Kind,
        val playReturned: Int,
        val playValid: Int,
        val cacheRows: Int,
        val cacheAvailable: Boolean,
        val pageMembershipObserved: Boolean,
    )

    fun assess(
        purchases: List<PurchaseFact>,
        cacheRows: Int,
        cacheAvailable: Boolean,
        pageLabels: List<String>,
    ): Result {
        val googleOne = purchases.filter { fact ->
            fact.products.any { it.startsWith("g1.") }
        }
        val valid = googleOne.count {
            it.state == Purchase.PurchaseState.PURCHASED && it.acknowledged
        }
        val page = pageLabels.any(::isMembershipLabel)
        val kind = when {
            valid > 0 -> Kind.PLAY_VALID_PURCHASE
            googleOne.isNotEmpty() -> Kind.PLAY_NON_FINAL_PURCHASE
            cacheRows > 0 && page -> Kind.PAGE_AND_CACHE_UNVERIFIED
            cacheRows > 0 -> Kind.CACHE_ONLY
            page -> Kind.PAGE_MEMBERSHIP_ONLY
            else -> Kind.NOTHING_OBSERVED
        }
        return Result(kind, googleOne.size, valid, cacheRows, cacheAvailable, page)
    }

    fun isMembershipLabel(value: String): Boolean {
        val normalized = value.lowercase()
        return "current plan" in normalized ||
            "当前方案" in value ||
            "google ai pro" in normalized ||
            "google ai ultra" in normalized
    }
}
