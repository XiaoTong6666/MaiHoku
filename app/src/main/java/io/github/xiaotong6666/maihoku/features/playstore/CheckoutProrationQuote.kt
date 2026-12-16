package io.github.xiaotong6666.maihoku.features.playstore

import org.json.JSONArray
import org.json.JSONObject
import java.math.BigDecimal

/** Safe observations from g1v2proration.py::parse; no screen text, credentials or purchase data retained. */
internal data class CheckoutProrationQuote(
    val firstPriceCandidate: String?,
    val priceSource: String?,
    val totalDays: Int?,
    val creditedDays: Int?,
    val startDates: List<String>,
    val recurringPrices: List<String>,
    val advertisedTrialMonths: Int? = null,
) {
    fun describe(): String = buildString {
        appendLine("Checkout observations (not an authoritative payment quote):")
        firstPriceCandidate?.let { appendLine("Possible amount: $it (source=$priceSource)") }
        advertisedTrialMonths?.let { appendLine("Advertised free trial: $it months; today's charge is not confirmed by this label") }
        totalDays?.let { appendLine("Displayed duration: $it days") }
        creditedDays?.let { appendLine("Displayed prorated days: $it days") }
        if (startDates.isNotEmpty()) appendLine("Displayed start dates: ${startDates.joinToString()}")
        if (recurringPrices.isNotEmpty()) appendLine("Displayed recurring prices: ${recurringPrices.joinToString()}")
        append("Only Play can confirm actual charges, taxes, credits and renewal dates.")
    }

    fun toJson(): JSONObject = JSONObject()
        .put("candidate", firstPriceCandidate ?: JSONObject.NULL)
        .put("source", priceSource ?: JSONObject.NULL)
        .put("total_days", totalDays ?: JSONObject.NULL)
        .put("credited_days", creditedDays ?: JSONObject.NULL)
        .put("dates", JSONArray(startDates))
        .put("recurring", JSONArray(recurringPrices))
        .put("trial_months", advertisedTrialMonths ?: JSONObject.NULL)

    companion object {
        private const val CURRENCY = "(?:US\\$|CA\\$|AU\\$|NZ\\$|JP\\$|NT\\$|HK\\$|JP¥|TRY|₺|₹|£|€|₩|¥|\\$)"
        private const val AMOUNT = "[0-9][0-9,.]{0,14}"
        private val amountPattern = Regex("($CURRENCY)\\s?($AMOUNT)")
        private val todayHeadingPattern = Regex(
            """^(?:今天|今日|本日|Today|Due today|Pay today|Charge today|Total today|Today's total|Amount due today|今天应付|今日应付|今天需支付|今日需支付|今天支付|今日支付|今天付款|今日付款|立即支付|现在支付|本日のお支払い|今日のお支払い)$""",
            RegexOption.IGNORE_CASE,
        )
        private val todayInlinePattern = Regex(
            """(?:今天应付|今日应付|今天需支付|今日需支付|今天支付|今日支付|今天付款|今日付款|立即支付|现在支付|本日のお支払い|今日のお支払い|Due today|Pay today|Charge today|Total today|Today's total|Amount due today|Today(?:'s)?)[^|\n]{0,60}?($CURRENCY\s?$AMOUNT)""",
            RegexOption.IGNORE_CASE,
        )
        private val daysAmountPattern = Regex("($CURRENCY\\s?$AMOUNT)\\s*[|]?\\s*\\d+\\s*天")
        private val creditPattern = Regex("(\\d+)\\s*天[（(]包含[^）)]*?折算出的\\s*(\\d+)\\s*天")
        private val daysPattern = Regex("(\\d+)\\s*天")
        private val startDatePattern = Regex(
            """(?:开始日期|開始日(?:付)?|Start date|Starts on|Billing starts)\s*[:：]?\s*(?:\|\s*)?(\d{4}年\d{1,2}月\d{1,2}日|\d{4}[-/.]\d{1,2}[-/.]\d{1,2}|[A-Za-z]{3,9}\s+\d{1,2},?\s+\d{4}|\d{1,2}\s+[A-Za-z]{3,9}\s+\d{4})""",
            RegexOption.IGNORE_CASE,
        )
        private val recurringPattern = Regex("""$CURRENCY\s?$AMOUNT\s*(?:/|per|毎)\s*(?:month|mo\.?|月|ヶ月|か月)""", RegexOption.IGNORE_CASE)
        private val trialPattern = Regex("免费试用\\s*(\\d+)\\s*(个月|年)")
        private val englishTrialPattern = Regex("free trial(?: for)?\\s*(\\d+)\\s*(months?|years?)", RegexOption.IGNORE_CASE)

        fun parse(labels: List<String>): CheckoutProrationQuote? {
            val safe = labels.take(180).map { it.trim().take(240) }.filter { it.isNotEmpty() }
            val source = safe.joinToString(" | ").take(15_000)
            val today = explicitTodayAmount(safe)
            val chineseTrial = trialPattern.find(source)
            val englishTrial = englishTrialPattern.find(source)
            val recurringMatches = recurringPattern.findAll(source).toList()
            val trialMonths = chineseTrial?.let {
                it.groupValues[1].toIntOrNull()?.let { n -> if (it.groupValues[2] == "年") n * 12 else n }
            } ?: englishTrial?.let {
                it.groupValues[1].toIntOrNull()?.let { n -> if (it.groupValues[2].startsWith("year", true)) n * 12 else n }
            }
            // A renewal price following a trial banner is not evidence of a charge today.
            val nearDays = if (today == null && trialMonths == null) daysAmountPattern.find(source)?.groupValues?.get(1) else null
            val minimum = if (today == null && nearDays == null && trialMonths == null) {
                amountPattern.findAll(source)
                    .filter { amount ->
                        recurringMatches.none { recurring ->
                            amount.range.first >= recurring.range.first &&
                                amount.range.last <= recurring.range.last
                        }
                    }
                    .mapNotNull { match ->
                        val numeric = match.groupValues[2].replace(",", "").toBigDecimalOrNull()
                        numeric?.let { it to match.value }
                    }.minByOrNull(Pair<BigDecimal, String>::first)?.second
            } else {
                null
            }
            val credit = creditPattern.find(source)
            val totalDays = credit?.groupValues?.get(1)?.toIntOrNull()
                ?: daysPattern.find(source)?.groupValues?.get(1)?.toIntOrNull()
            val credited = credit?.groupValues?.get(2)?.toIntOrNull()
            val dates = startDatePattern.findAll(source).map { it.groupValues[1] }.take(10).toList()
            val recurring = recurringMatches.asSequence().map { it.value }.take(10).toList()
            if (today == null && nearDays == null && minimum == null && totalDays == null &&
                dates.isEmpty() && recurring.isEmpty() && trialMonths == null
            ) {
                return null
            }
            return CheckoutProrationQuote(
                firstPriceCandidate = today ?: nearDays ?: minimum,
                priceSource = when {
                    today != null -> "today_label"
                    nearDays != null -> "days_label"
                    minimum != null -> "minimum_visible_price"
                    trialMonths != null -> "advertised_trial_only"
                    else -> null
                },
                totalDays = totalDays,
                creditedDays = credited,
                startDates = dates,
                recurringPrices = recurring,
                advertisedTrialMonths = trialMonths,
            )
        }

        private fun explicitTodayAmount(labels: List<String>): String? {
            for ((index, label) in labels.withIndex()) {
                todayInlinePattern.find(label)?.groupValues?.get(1)?.let { return it }
                if (!todayHeadingPattern.matches(label)) continue
                for (neighbor in listOfNotNull(labels.getOrNull(index + 1), labels.getOrNull(index - 1))) {
                    // A renewal rate next to a generic "Today" heading is not enough to assert today's charge.
                    if (recurringPattern.containsMatchIn(neighbor)) continue
                    amountPattern.find(neighbor)?.value?.let { return it }
                }
            }
            return null
        }

        fun fromJson(json: JSONObject): CheckoutProrationQuote = CheckoutProrationQuote(
            if (json.isNull("candidate")) null else json.optString("candidate").ifBlank { null },
            if (json.isNull("source")) null else json.optString("source").ifBlank { null },
            json.optInt("total_days").takeIf { !json.isNull("total_days") },
            json.optInt("credited_days").takeIf { !json.isNull("credited_days") },
            json.getJSONArray("dates").let { array -> (0 until array.length()).map { array.getString(it) } },
            json.getJSONArray("recurring").let { array -> (0 until array.length()).map { array.getString(it) } },
            json.optInt("trial_months").takeIf { !json.isNull("trial_months") && it > 0 },
        )
    }
}
