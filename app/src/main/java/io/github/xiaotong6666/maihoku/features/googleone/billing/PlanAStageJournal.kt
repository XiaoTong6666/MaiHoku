package io.github.xiaotong6666.maihoku.features.googleone.billing

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest

/** On-device checkout observation, not an entitlement or transaction verification service. */
internal object PlanAStageObservation {
    data class Pending(
        val stage: String,
        val before: Set<String>,
        val expected: Set<String>,
        val launchedAt: Long,
        val oldTokenFingerprint: String? = null,
    )

    data class Observation(val products: Set<String>, val acknowledged: Boolean, val tokenFingerprint: String?)
    enum class State {
        NO_PENDING,
        STILL_OLD,
        POSSIBLY_DEFERRED,
        EXPECTED_OBSERVED,
        UNACKNOWLEDGED,
        OLD_TOKEN_REUSED,
        OTHER_STATE,
        AMBIGUOUS,
    }

    /** A matching product list alone is insufficient to assert that a new purchase was made. */
    fun reconcile(pending: Pending?, purchasedOrders: List<Observation>): State {
        if (pending == null) return State.NO_PENDING
        if (purchasedOrders.size > 1) return State.AMBIGUOUS
        val current = purchasedOrders.singleOrNull()
        if (current?.products == pending.expected) {
            if (!current.acknowledged) return State.UNACKNOWLEDGED
            if (pending.oldTokenFingerprint != null &&
                current.tokenFingerprint == pending.oldTokenFingerprint
            ) {
                return State.OLD_TOKEN_REUSED
            }
            return State.EXPECTED_OBSERVED
        }
        if (current?.products == pending.before) {
            // Strip-base may take effect at renewal. The same old purchase is NOT proof
            // of a deferred change: keep the attempt pending until Play shows the result.
            if (pending.stage == "STRIP_BASE" && current.acknowledged) return State.POSSIBLY_DEFERRED
            return State.STILL_OLD
        }
        return State.OTHER_STATE
    }

    /** Store a fingerprint to correlate observed purchases. */
    fun tokenFingerprint(token: String?): String? = token?.takeIf(String::isNotBlank)?.let { value ->
        MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }

    fun encode(pending: Pending): String = JSONObject()
        .put("stage", pending.stage)
        .put("before", JSONArray(pending.before.sorted()))
        .put("expected", JSONArray(pending.expected.sorted()))
        .put("launched_at", pending.launchedAt)
        .put("old_token_sha256", pending.oldTokenFingerprint ?: JSONObject.NULL)
        .toString()

    fun decode(json: String?): Pending? = runCatching {
        if (json == null) return null
        val root = JSONObject(json)
        fun set(name: String): Set<String> {
            val array = root.getJSONArray(name)
            require(array.length() <= 5)
            return (0 until array.length()).map { array.getString(it) }.toSet()
        }
        Pending(
            root.getString("stage"),
            set("before"),
            set("expected"),
            root.getLong("launched_at"),
            root.optString("old_token_sha256").takeIf { it.matches(Regex("[0-9a-f]{64}")) },
        )
    }.getOrNull()
}

internal class PlanAStageJournal(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("maihoku_googleone_plan_a", Context.MODE_PRIVATE)

    data class History(
        val stage: String,
        val state: PlanAStageObservation.State,
        val launchedAt: Long,
        val observedAt: Long,
    )

    fun pending(): PlanAStageObservation.Pending? = PlanAStageObservation.decode(prefs.getString("pending", null))

    fun history(): List<History> = runCatching {
        val rows = JSONArray(prefs.getString("history", "[]"))
        (0 until rows.length()).map { index ->
            val row = rows.getJSONObject(index)
            History(
                row.getString("stage"),
                PlanAStageObservation.State.valueOf(row.getString("state")),
                row.getLong("launched_at"),
                row.getLong("observed_at"),
            )
        }
    }.getOrDefault(emptyList())

    fun record(stage: GoogleOneItemPlan.Stage, plan: GoogleOneItemPlan.Plan, oldPurchaseToken: String?) {
        prefs.edit().putString(
            "pending",
            PlanAStageObservation.encode(
                PlanAStageObservation.Pending(
                    stage.name,
                    plan.oldProducts,
                    plan.newProducts,
                    System.currentTimeMillis(),
                    PlanAStageObservation.tokenFingerprint(oldPurchaseToken),
                ),
            ),
        ).apply()
    }

    fun recordObservation(pending: PlanAStageObservation.Pending, state: PlanAStageObservation.State) {
        val rows = history().toMutableList()
        val last = rows.lastOrNull()
        if (last?.launchedAt == pending.launchedAt && last.state == state) return
        rows += History(pending.stage, state, pending.launchedAt, System.currentTimeMillis())
        val json = JSONArray()
        rows.takeLast(12).forEach { row ->
            json.put(
                JSONObject()
                    .put("stage", row.stage)
                    .put("state", row.state.name)
                    .put("launched_at", row.launchedAt)
                    .put("observed_at", row.observedAt),
            )
        }
        prefs.edit().putString("history", json.toString()).apply()
    }

    fun clear() {
        prefs.edit().remove("pending").apply()
    }
}
