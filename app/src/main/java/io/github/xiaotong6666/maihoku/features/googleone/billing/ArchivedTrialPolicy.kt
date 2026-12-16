package io.github.xiaotong6666.maihoku.features.googleone.billing

/** Trial SKU selection derived from the updated archived trial rules. */
internal object ArchivedTrialPolicy {
    data class Candidate(val productId: String, val hasToken: Boolean, val phases: List<OfferPhase>)
    data class Result(val matchedIndices: List<Int>, val excludedMonths: List<String>)

    private val period = Regex("P(?:(\\d+)Y)?(?:(\\d+)M)?(?:(\\d+)W)?(?:(\\d+)D)?")

    /** The original archive uses 30-day approximate months when comparing W/D trial periods. */
    fun periodMonths(value: String): Double {
        val match = period.matchEntire(value.trim()) ?: return 0.0
        val (y, m, w, d) = match.destructured
        return (y.toDoubleOrNull() ?: 0.0) * 12 + (m.toDoubleOrNull() ?: 0.0) +
            (w.toDoubleOrNull() ?: 0.0) * 7 / 30 + (d.toDoubleOrNull() ?: 0.0) / 30
    }

    fun select(candidates: List<Candidate>): Result {
        val seen = mutableSetOf<String>()
        val matches = ArrayList<Pair<Int, Double>>()
        val excluded = ArrayList<String>()
        for ((index, candidate) in candidates.withIndex()) {
            if (candidate.productId.isBlank() || !candidate.hasToken || candidate.productId in seen) continue
            val first = candidate.phases.firstOrNull() ?: continue
            if (first.amountMicros != 0L) continue
            val months = periodMonths(first.billingPeriod)
            if (months <= 0) continue
            seen += candidate.productId
            if (listOf(15.0, 18.0).any { kotlin.math.abs(months - it) < 0.01 }) {
                excluded += candidate.productId
            } else {
                matches += index to months
            }
        }
        return Result(matches.sortedBy { it.second }.map { it.first }, excluded)
    }
}

/** Same archived preference for a positive-price single phase: P1Y before P1M. */
internal object PlanAOfferPolicy {
    fun rankedIndices(offers: List<List<OfferPhase>>): List<Int> = offers.indices.filter { isOrdinaryPaid(offers[it]) }
        .sortedByDescending { offers[it][0].billingPeriod == "P1Y" }

    fun isOrdinaryPaid(phases: List<OfferPhase>) = phases.size == 1 &&
        phases[0].amountMicros > 0 && phases[0].billingPeriod in setOf("P1Y", "P1M")
}
