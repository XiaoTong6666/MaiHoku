package io.github.xiaotong6666.maihoku.features.googleone.billing

/**
 * Pure planning for the archived multi-product experiments.
 *
 * This only selects and orders Play-returned offers. It never opens BillingFlow.
 */
internal object GoogleOneArchiveBundlePlanner {
    data class Candidate(
        val productId: String,
        val hasOfferToken: Boolean,
        val phases: List<OfferPhase>,
    )

    data class TrialPack(
        val selectedIndices: List<Int>,
        val excludedProducts: List<String>,
        val omittedIndices: List<Int>,
    )

    fun trialPack(candidates: List<Candidate>, maxItems: Int = 5): TrialPack {
        require(maxItems > 0)
        val selected = ArchivedTrialPolicy.select(candidates.map { it.toTrialCandidate() })
        return TrialPack(
            selected.matchedIndices.take(maxItems),
            selected.excludedMonths,
            selected.matchedIndices.drop(maxItems),
        )
    }

    private fun Candidate.toTrialCandidate() = ArchivedTrialPolicy.Candidate(productId, hasOfferToken, phases)
}
