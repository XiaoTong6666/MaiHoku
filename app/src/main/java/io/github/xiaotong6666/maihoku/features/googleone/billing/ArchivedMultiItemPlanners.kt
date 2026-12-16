package io.github.xiaotong6666.maihoku.features.googleone.billing

/**
 * Pure planners migrated from the archived multi-item experiments.
 *
 * They only choose Play-returned offers. Checkout is handled by the shared multi-item engine.
 */
internal object ArchivedMegaCartPlanner {
    data class CatalogEntry(
        val productId: String,
        val preferredOfferId: String,
        val productLine: String,
    )

    data class Candidate(
        val productId: String,
        val offerId: String?,
        val hasOfferToken: Boolean,
        val phases: List<OfferPhase>,
    )

    data class Plan(
        val selectedIndices: List<Int>,
        val missingProducts: List<String>,
        val fallbackProducts: List<String>,
    )

    val catalog = listOf(
        CatalogEntry("g1.play.helium", "eft-12mo", "helium"),
        CatalogEntry("g1.play.helium.student", "eft-12mo", "helium"),
        CatalogEntry("g1.play.2tb.ai", "eft-3mo", "plus2tb"),
        CatalogEntry("g1.2tb.ai.subs_variant", "12months-eft", "pro"),
        CatalogEntry("g1.2tb.ai.12months_eft", "eft-12months", "pro"),
        CatalogEntry("g1.2tb.ai.4months_eft", "eft-4months", "pro"),
        CatalogEntry("g1.2tb.ai.3months_eft", "eft-3months", "pro"),
        CatalogEntry("g1.2tb.ai.2months_eft", "eft-2months", "pro"),
        CatalogEntry("g1.2tb.1year_eft", "freetrial", "sto2tb"),
        CatalogEntry("g1.2tb.3months_eft", "freetrial", "sto2tb"),
        CatalogEntry("g1.2tb.1month_eft", "freetrial", "sto2tb"),
        CatalogEntry("g1.30gb.1month_eft", "eft-1month", "sto30gb"),
    )

    private val safeProducts = listOf(
        "g1.play.helium",
        "g1.play.2tb.ai",
        "g1.2tb.ai.subs_variant",
        "g1.2tb.1year_eft",
        "g1.30gb.1month_eft",
    )

    fun productIds(safe: Boolean): List<String> = if (safe) safeProducts else catalog.map { it.productId }

    fun plan(candidates: List<Candidate>, safe: Boolean): Plan {
        val wanted = productIds(safe)
        val catalogByProduct = catalog.associateBy { it.productId }
        val chosen = arrayListOf<Int>()
        val missing = arrayListOf<String>()
        val fallback = arrayListOf<String>()
        for (productId in wanted) {
            val expected = catalogByProduct.getValue(productId)
            val matches = candidates.withIndex().filter {
                it.value.productId == productId &&
                    it.value.hasOfferToken &&
                    it.value.phases.isNotEmpty()
            }
            val preferred = matches.firstOrNull { it.value.offerId == expected.preferredOfferId }
            val selected = preferred ?: matches.firstOrNull {
                it.value.phases.firstOrNull()?.amountMicros == 0L
            }
            if (selected == null) {
                missing += productId
            } else {
                chosen += selected.index
                if (preferred == null) fallback += productId
            }
        }
        return Plan(chosen, missing, fallback)
    }
}

internal object ArchivedProUltraStackPlanner {
    val trialProducts = listOf(
        "g1.2tb.ai.12months_eft",
        "g1.2tb.ai.9months_eft",
        "g1.2tb.ai.6months_eft",
        "g1.2tb.ai.4months_eft",
        "g1.2tb.ai.3months_eft",
        "g1.2tb.ai.2months_eft",
        "g1.2tb.ai.1month_eft",
        "g1.2tb.ai.subs_variant",
        "g1.5tb.ai.12months_eft",
        "g1.5tb.ai.6months_eft",
        "g1.30tb.ai.12months_eft",
        "g1.play.2tb.ai",
        "g1.play.2tb.ai.student",
        "g1.play.ai",
        "g1.ai.2tb.12months_eft",
        "g1.ai.5tb.12months_eft",
        "g1.gemini.2tb.12months_eft",
    )

    data class Plan(
        val trialIndices: List<Int>,
        val ultraIndex: Int?,
        val excludedProducts: List<String>,
    ) {
        val orderedIndices: List<Int> get() = trialIndices + listOfNotNull(ultraIndex)
    }

    fun plan(
        candidates: List<GoogleOneArchiveBundlePlanner.Candidate>,
        ultraProductId: String = "g1.ai.pro",
    ): Plan {
        val seen = linkedSetOf<String>()
        val trials = arrayListOf<Pair<Int, Double>>()
        val excluded = arrayListOf<String>()
        val ultraIndex = candidates.indexOfFirst {
            it.productId == ultraProductId && it.hasOfferToken && it.phases.isNotEmpty()
        }.takeIf { it >= 0 }
        for ((index, candidate) in candidates.withIndex()) {
            if (candidate.productId !in trialProducts ||
                !candidate.hasOfferToken ||
                candidate.phases.isEmpty() ||
                !seen.add(candidate.productId)
            ) {
                continue
            }
            val first = candidate.phases.first()
            val months = ArchivedTrialPolicy.periodMonths(first.billingPeriod)
            if (first.amountMicros != 0L || months <= 0.0) continue
            if (listOf(15.0, 18.0).any { kotlin.math.abs(months - it) < 0.01 }) {
                excluded += candidate.productId
            } else {
                trials += index to months
            }
        }
        return Plan(
            trials.sortedBy { it.second }.map { it.first },
            ultraIndex,
            excluded,
        )
    }
}
