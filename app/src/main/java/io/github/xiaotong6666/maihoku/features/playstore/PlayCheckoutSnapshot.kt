package io.github.xiaotong6666.maihoku.features.playstore

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** Observed Play checkout fields. */
internal data class PlayCheckoutSnapshot(
    val observedAt: Long,
    val state: State,
    val amount: String?,
    val currency: String?,
    val subscribeButton: Boolean,
    val proration: CheckoutProrationQuote? = null,
    val diagnosticLabels: List<String> = emptyList(),
) {
    enum class State { CHECKOUT, AUTH_REQUIRED, REFUSED, ERROR, UNKNOWN }

    companion object {
        private val amountPattern = Regex(
            """(US\$|CA\$|AU\$|NZ\$|JP\$|NT\$|HK\$|JP¥|TRY|₺|₹|£|€|₩|¥|\$)\s*([0-9][0-9,.]{0,15})""",
            RegexOption.IGNORE_CASE,
        )

        /** Parse labels collected from the Play checkout window. */
        fun analyze(labels: List<String>, at: Long = System.currentTimeMillis()): PlayCheckoutSnapshot {
            val safe = labels.take(180).map { it.trim().take(240) }
            val quote = CheckoutProrationQuote.parse(safe)
            // Only an explicit today-charge label can authorize an amount-gated UI affordance.
            // A standalone monthly renewal price is not the amount due today.
            val amount = quote?.firstPriceCandidate?.takeIf { quote.priceSource == "today_label" }
                ?.let(amountPattern::find)
            val verify = safe.any {
                it.contains("Verify", true) || it.contains("本人確認") || it.contains("お支払いの確認") ||
                    it.contains("确认是您本人") ||
                    it.contains("验证身份") || it.contains("需要验证") || it.contains("验证购买")
            }
            val refused = safe.any {
                it.contains("无法购买") || it.contains("无法更改") || it.contains("无法变更") ||
                    it.contains("purchase unavailable", true) || it.contains("item unavailable", true) ||
                    it.contains("cannot change your subscription", true) ||
                    it.contains("can't change your subscription", true) ||
                    it.contains("cannot change your plan", true) ||
                    it.contains("can't change your plan", true) ||
                    it.contains("定期購入を変更できません")
            }
            val error = safe.any { it.contains("错误") || it.contains("エラー") || it.contains("Something went wrong", true) }
            val button = safe.any {
                it.equals("Subscribe", true) || it == "订阅" || it == "定期購入" ||
                    it.contains("Start free trial", true) || it == "开始免费试用"
            }
            val state = when {
                refused -> State.REFUSED
                error -> State.ERROR
                verify -> State.AUTH_REQUIRED
                button || amount != null || quote != null -> State.CHECKOUT
                else -> State.UNKNOWN
            }
            return PlayCheckoutSnapshot(
                at,
                state,
                amount?.groupValues?.get(2),
                amount?.groupValues?.get(1),
                button,
                if (state == State.CHECKOUT) quote else null,
                PlayCheckoutLabelDiagnostics.collect(safe),
            )
        }
    }
}

internal object PlayCheckoutLabelDiagnostics {
    private val relevant = Regex(
        """(?i)(?:US\$|CA\$|AU\$|NZ\$|JP\$|NT\$|HK\$|JP¥|TRY|₺|₹|£|€|₩|¥|\$|today|due|pay|charge|total|start date|starts on|billing starts|subscribe|free trial|renew|month|year|今天|今日|应付|支付|付款|开始日期|订阅|免费试用|续订|每月|每年|本日|お支払い|開始日|定期購入|無料|更新|月|年)""",
    )
    private val email = Regex("""[A-Z0-9._%+-]+@[A-Z0-9.-]+\.[A-Z]{2,}""", RegexOption.IGNORE_CASE)
    private val longNumber = Regex("""\b\d{7,}\b""")

    fun collect(labels: List<String>): List<String> = labels.asSequence()
        .map(String::trim)
        .filter(String::isNotEmpty)
        .filter(relevant::containsMatchIn)
        .map { email.replace(it, "<email>") }
        .map { longNumber.replace(it, "<number>") }
        .map { it.take(180) }
        .distinct()
        .take(24)
        .toList()
}

internal class PlayCheckoutSnapshotStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("maihoku_play_checkout", Context.MODE_PRIVATE)

    fun save(value: PlayCheckoutSnapshot): Boolean {
        val previous = load()
        if (previous?.copy(observedAt = value.observedAt) == value &&
            value.observedAt - previous.observedAt < 1_500L
        ) {
            return false
        }
        prefs.edit().putString(
            "snapshot",
            JSONObject()
                .put("at", value.observedAt)
                .put("state", value.state.name)
                .put("amount", value.amount ?: JSONObject.NULL)
                .put("currency", value.currency ?: JSONObject.NULL)
                .put("subscribeButton", value.subscribeButton)
                .put("proration", value.proration?.toJson() ?: JSONObject.NULL)
                .put("diagnosticLabels", JSONArray(value.diagnosticLabels))
                .toString(),
        ).apply()
        return true
    }

    fun load(): PlayCheckoutSnapshot? = runCatching {
        val json = JSONObject(prefs.getString("snapshot", null) ?: return null)
        PlayCheckoutSnapshot(
            json.getLong("at"),
            PlayCheckoutSnapshot.State.valueOf(json.getString("state")),
            if (json.isNull("amount")) null else json.getString("amount"),
            if (json.isNull("currency")) null else json.getString("currency"),
            json.getBoolean("subscribeButton"),
            json.optJSONObject("proration")?.let(CheckoutProrationQuote::fromJson),
            json.optJSONArray("diagnosticLabels")?.let { array ->
                (0 until array.length()).map { array.getString(it) }
            }.orEmpty(),
        )
    }.getOrNull()

    fun clear() = prefs.edit().remove("snapshot").apply()

    /** Off by default; every checkout requires a new two-step user authorization. */
    fun assistanceEnabled(): Boolean = prefs.getBoolean("assist_once", false) &&
        (System.currentTimeMillis() - prefs.getLong("armed_at", 0L)) in 0..180_000L

    fun setAssistanceEnabled(enabled: Boolean) {
        prefs.edit()
            .putBoolean("assist_once", enabled)
            .putLong("armed_at", if (enabled) System.currentTimeMillis() else 0L)
            .commit()
    }
}
