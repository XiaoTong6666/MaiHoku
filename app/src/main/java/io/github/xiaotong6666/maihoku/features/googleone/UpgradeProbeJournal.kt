package io.github.xiaotong6666.maihoku.features.googleone

import android.content.Context
import io.github.xiaotong6666.maihoku.features.googleone.catalog.ArchiveSkuProfiles
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.util.UUID

internal object UpgradeProbeIntegrity {
    data class State(val consistent: Boolean, val complete: Boolean)

    fun evaluate(candidates: List<String>, completed: List<String>, pending: String?): State {
        val prefixMatches = completed == candidates.take(completed.size)
        val pendingMatches = pending == null || pending == candidates.getOrNull(completed.size)
        val distinct = completed.distinct().size == completed.size
        val consistent = prefixMatches && pendingMatches && distinct
        return State(
            consistent,
            consistent && pending == null && completed.size == candidates.size,
        )
    }
}

/** Stores upgrade probe attempts and their checkout observations. */
internal class UpgradeProbeJournal(context: Context) {
    enum class SourceMode { UPGRADE, ORDINARY }

    data class Attempt(val sku: String, val startedAt: Long, val launchedAt: Long = 0L, val id: String = "")
    data class Result(val sku: String, val status: String, val code: Int?, val detail: String, val at: Long)

    private val prefs = context.applicationContext.getSharedPreferences("maihoku_googleone_upgrade_probe", Context.MODE_PRIVATE)
    val candidates: List<String> get() = ArchiveSkuProfiles.candidates(ArchiveSkuProfiles.Profile.UPGRADE_PROBE)

    var mode: Int
        get() = prefs.getInt("mode", 5)
        set(value) {
            require(value in 1..5)
            check(pending == null && results.isEmpty())
            prefs.edit().putInt("mode", value).commit()
        }

    var sourceMode: SourceMode
        get() = runCatching {
            SourceMode.valueOf(prefs.getString("source_mode", SourceMode.UPGRADE.name)!!)
        }.getOrDefault(SourceMode.UPGRADE)
        set(value) {
            check(pending == null && results.isEmpty())
            prefs.edit().putString("source_mode", value.name).commit()
        }

    val pending: Attempt?
        get() = runCatching {
            JSONObject(prefs.getString("pending", null) ?: return null).let {
                Attempt(it.getString("sku"), it.getLong("startedAt"), it.optLong("launchedAt"), it.optString("id"))
            }
        }.getOrNull()?.takeIf { it.sku in candidates }

    val results: List<Result>
        get() = runCatching {
            val list = JSONArray(prefs.getString("results", "[]"))
            (0 until list.length()).map { i ->
                list.getJSONObject(i).let {
                    Result(
                        it.getString("sku"),
                        it.getString("status"),
                        it.optInt("code").takeUnless { _ -> it.isNull("code") },
                        it.optString("detail"),
                        it.getLong("at"),
                    )
                }
            }
        }.getOrDefault(emptyList())

    val next: String? get() = candidates.getOrNull(results.size)

    fun integrity(): UpgradeProbeIntegrity.State = UpgradeProbeIntegrity.evaluate(candidates, results.map { it.sku }, pending?.sku)

    private fun fingerprint(token: String): String = MessageDigest.getInstance("SHA-256")
        .digest(token.toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it.toInt() and 0xff) }

    fun matchesSource(token: String): Boolean = token.isNotBlank() &&
        prefs.getString("old_purchase", null) == fingerprint(token)

    /** The original script reused one initial purchase. Keep its identity, but not its token. */
    fun acceptSource(token: String): Boolean {
        if (token.isBlank()) return false
        val previous = prefs.getString("old_purchase", null)
        return if (previous == null) {
            prefs.edit().putString("old_purchase", fingerprint(token)).commit()
        } else {
            previous == fingerprint(token)
        }
    }

    fun begin(sku: String): Boolean {
        if (pending != null || next != sku) return false
        val now = System.currentTimeMillis()
        return prefs.edit().putString(
            "pending",
            JSONObject()
                .put("sku", sku).put("startedAt", now).put("launchedAt", 0L)
                .put("id", UUID.randomUUID().toString()).toString(),
        ).commit()
    }

    fun markLaunched(sku: String, whenMs: Long = System.currentTimeMillis()): Boolean {
        val attempt = pending ?: return false
        if (attempt.sku != sku) return false
        return prefs.edit().putString(
            "pending",
            JSONObject().put("sku", sku)
                .put("startedAt", attempt.startedAt).put("launchedAt", whenMs)
                .put("id", attempt.id).toString(),
        ).commit()
    }

    fun finish(sku: String, status: String, code: Int? = null, detail: String = ""): Boolean {
        if (pending?.sku != sku || next != sku) return false
        val records = JSONArray()
        for (entry in results + Result(sku, status, code, detail.take(120), System.currentTimeMillis())) {
            records.put(
                JSONObject().put("sku", entry.sku).put("status", entry.status)
                    .put("code", entry.code ?: JSONObject.NULL).put("detail", entry.detail).put("at", entry.at),
            )
        }
        return prefs.edit().putString("results", records.toString()).remove("pending").commit()
    }

    fun reset() = prefs.edit().clear().commit()

    /** Matches the original {sku: [classification, message]} report, with safe metadata. */
    fun report(): String = JSONObject().apply {
        for (entry in results) {
            put(
                entry.sku,
                JSONArray().put(entry.status).put(
                    listOfNotNull(entry.code?.let { "code=$it" }, entry.detail.ifBlank { null }).joinToString(" · "),
                ),
            )
        }
    }.toString(2)
}
