package io.github.xiaotong6666.maihoku.features.googleone.billing

/** Preflight checks only; Play decides which subscription/add-on combinations are legal. */
internal object GoogleOneMultiCartPolicy {
    data class Rules(
        val minItems: Int = 2,
        val maxItems: Int = 5,
        val requireSameRecurringPeriod: Boolean = true,
    )

    data class Item(val productId: String, val recurringPeriod: String?, val phaseCount: Int)
    data class OfferTerms(
        val productId: String,
        val offerId: String,
        val phases: List<OfferPhase>,
    )
    data class Preflight(
        val error: Error?,
        val currencies: Set<String>,
        val mixedCurrencies: Boolean,
        val lines: List<String>,
    )

    enum class Error {
        TOO_FEW,
        TOO_MANY,
        DUPLICATE_PRODUCT,
        NO_RECURRING_PHASE,
        DIFFERENT_RECURRENCE,
        NO_PRICING_PHASES,
    }

    fun check(items: List<Item>, rules: Rules = Rules()): Error? {
        if (items.size < rules.minItems) return Error.TOO_FEW
        if (items.size > rules.maxItems) return Error.TOO_MANY
        if (items.map { it.productId }.distinct().size != items.size) return Error.DUPLICATE_PRODUCT
        if (items.any { it.phaseCount == 0 }) return Error.NO_PRICING_PHASES
        if (rules.requireSameRecurringPeriod) {
            if (items.any { it.recurringPeriod.isNullOrBlank() }) return Error.NO_RECURRING_PHASE
            if (items.map { it.recurringPeriod }.distinct().size != 1) return Error.DIFFERENT_RECURRENCE
        }
        return null
    }

    fun recurringPeriod(phases: List<OfferPhase>): String? = phases.lastOrNull {
        it.billingCycles == 0 && it.billingPeriod.isNotBlank()
    }?.billingPeriod

    fun preflight(items: List<OfferTerms>, rules: Rules = Rules()): Preflight {
        val error = check(
            items.map {
                Item(it.productId, recurringPeriod(it.phases), it.phases.size)
            },
            rules,
        )
        val currencies = items.flatMap { item ->
            item.phases.mapNotNull { phase -> phase.currencyCode.takeIf(String::isNotBlank) }
        }.toSet()
        val lines = items.map { item ->
            val first = item.phases.firstOrNull()
            val recurring = item.phases.lastOrNull {
                it.billingCycles == 0 && it.billingPeriod.isNotBlank()
            }
            buildString {
                append(item.productId)
                append(" / ").append(item.offerId)
                append(" | first=")
                append(first?.formattedPrice?.ifBlank { first.amountMicros.toString() } ?: "?")
                append(" ").append(first?.billingPeriod.orEmpty())
                append(" | recurring=")
                append(recurring?.formattedPrice?.ifBlank { recurring.amountMicros.toString() } ?: "?")
                append(" ").append(recurring?.billingPeriod.orEmpty())
            }
        }
        return Preflight(error, currencies, currencies.size > 1, lines)
    }
}
