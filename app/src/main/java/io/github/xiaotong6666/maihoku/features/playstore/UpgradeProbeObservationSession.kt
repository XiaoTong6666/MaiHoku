package io.github.xiaotong6666.maihoku.features.playstore

import android.content.Context

/** Attempt-bound observation window for one manually opened checkout page. */
internal class UpgradeProbeObservationSession(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(
        "maihoku_upgrade_probe_observation",
        Context.MODE_PRIVATE,
    )

    data class Window(val id: String, val since: Long, val until: Long)
    data class Observation(val id: String, val at: Long, val status: String, val price: String, val days: Int)

    fun observe(id: String, now: Long = System.currentTimeMillis()): Boolean {
        if (id.isBlank()) return false
        return prefs.edit()
            .putString("id", id)
            .putLong("since", now)
            .putLong("until", now + WINDOW_MS)
            .remove("result_id")
            .remove("result")
            .remove("price")
            .remove("days")
            .remove("seen_at")
            .commit()
    }

    fun active(now: Long = System.currentTimeMillis()): Window? {
        val id = prefs.getString("id", null) ?: return null
        val since = prefs.getLong("since", 0L)
        val until = prefs.getLong("until", 0L)
        return if (since > 0L && now in since..until) Window(id, since, until) else null
    }

    fun finish(
        id: String,
        status: String,
        snapshot: PlayCheckoutSnapshot?,
        now: Long = System.currentTimeMillis(),
    ): Boolean {
        if (active(now)?.id != id) return false
        return prefs.edit()
            .remove("id")
            .remove("since")
            .remove("until")
            .putString("result_id", id)
            .putString("result", status)
            .putLong("seen_at", snapshot?.observedAt ?: now)
            .putString("price", snapshot?.proration?.firstPriceCandidate.orEmpty().take(80))
            .putInt("days", snapshot?.proration?.totalDays ?: 0)
            .commit()
    }

    fun result(id: String): Observation? {
        if (id.isBlank() || prefs.getString("result_id", null) != id) return null
        return Observation(
            id,
            prefs.getLong("seen_at", 0L),
            prefs.getString("result", null) ?: return null,
            prefs.getString("price", "").orEmpty(),
            prefs.getInt("days", 0),
        )
    }

    fun disarm(id: String) {
        if (prefs.getString("id", null) == id) {
            prefs.edit().remove("id").remove("since").remove("until").commit()
        }
    }

    private companion object {
        const val WINDOW_MS = 45_000L
    }
}
