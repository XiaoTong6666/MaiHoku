package io.github.xiaotong6666.maihoku.features.googleone.billing

import android.content.Context
import com.android.billingclient.api.Purchase
import org.json.JSONArray
import org.json.JSONObject

internal object ManualTrialStageObservation {
    data class Pending(
        val productId: String,
        val launchedAt: Long,
        val baselineKeys: Set<String> = emptySet(),
    )
    data class Observation(
        val products: Set<String>,
        val state: Int,
        val acknowledged: Boolean,
        val purchaseTime: Long = 0L,
    ) {
        val key: String
            get() = products.sorted().joinToString(",") + "@" + purchaseTime + ":" + state + ":" + acknowledged
    }

    enum class State {
        NO_PENDING,
        WAITING,
        EXPECTED_OBSERVED,
        EXISTING_MATCH,
        UNACKNOWLEDGED,
        TIMED_OUT,
        AMBIGUOUS,
    }

    fun reconcile(
        pending: Pending?,
        purchases: List<Observation>,
        nowMs: Long = System.currentTimeMillis(),
        timeoutMs: Long = 15 * 60_000L,
    ): State {
        if (pending == null) return State.NO_PENDING
        val matching = purchases.filter {
            it.state == Purchase.PurchaseState.PURCHASED && pending.productId in it.products
        }
        val newMatches = matching.filter { it.key !in pending.baselineKeys }
        if (newMatches.size > 1) return State.AMBIGUOUS
        val current = newMatches.singleOrNull()
        if (current == null) {
            if (matching.isNotEmpty()) return State.EXISTING_MATCH
            return if (nowMs - pending.launchedAt >= timeoutMs) State.TIMED_OUT else State.WAITING
        }
        return if (current.acknowledged) State.EXPECTED_OBSERVED else State.UNACKNOWLEDGED
    }

    fun baselineKeys(purchases: List<Observation>): Set<String> = purchases.mapTo(linkedSetOf()) { it.key }
}

internal class ManualTrialStageJournal(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(
        "maihoku_googleone_manual_trial",
        Context.MODE_PRIVATE,
    )

    fun pending(): ManualTrialStageObservation.Pending? = runCatching {
        val root = JSONObject(prefs.getString("pending", null) ?: return null)
        val baseline = root.optJSONArray("baseline")
        ManualTrialStageObservation.Pending(
            root.getString("product"),
            root.getLong("launched_at"),
            if (baseline == null) {
                emptySet()
            } else {
                (0 until baseline.length()).mapTo(linkedSetOf()) { baseline.getString(it) }
            },
        )
    }.getOrNull()

    fun completed(): List<String> = runCatching {
        val rows = JSONArray(prefs.getString("completed", "[]"))
        (0 until rows.length()).map(rows::getString).distinct()
    }.getOrDefault(emptyList())

    fun recordPending(productId: String): Boolean = recordPending(productId, emptySet())

    fun recordPending(productId: String, baselineKeys: Set<String>): Boolean {
        if (productId.isBlank() || pending() != null) return false
        val baseline = JSONArray()
        baselineKeys.take(64).forEach(baseline::put)
        return prefs.edit()
            .putString(
                "pending",
                JSONObject()
                    .put("product", productId)
                    .put("launched_at", System.currentTimeMillis())
                    .put("baseline", baseline)
                    .toString(),
            )
            .putString("last_state", ManualTrialStageObservation.State.WAITING.name)
            .commit()
    }

    fun recordObservation(state: ManualTrialStageObservation.State) {
        val pending = pending()
        val editor = prefs.edit().putString("last_state", state.name)
        if (state == ManualTrialStageObservation.State.EXPECTED_OBSERVED && pending != null) {
            val completed = completed().toMutableList()
            if (pending.productId !in completed) completed += pending.productId
            editor.putString("completed", JSONArray(completed).toString()).remove("pending")
        }
        editor.apply()
    }

    fun clearPending() = prefs.edit()
        .remove("pending")
        .putString("last_state", ManualTrialStageObservation.State.NO_PENDING.name)
        .apply()

    fun reset() = prefs.edit().clear().apply()
}
