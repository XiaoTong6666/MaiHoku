package io.github.xiaotong6666.maihoku.features.googleone.query

import android.content.Context
import android.os.Build
import io.github.xiaotong6666.maihoku.R
import io.github.xiaotong6666.maihoku.features.billing.PlayBillingCompatibility
import io.github.xiaotong6666.maihoku.hook.ModuleResources
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.util.Locale

/** Compares offers returned in two completed scans, not global Play catalog availability. */
internal object GoogleOneSkuDiff {
    internal const val MAX_PRODUCTS = 512

    /** Only comparable scan scopes are candidates for a historical diff. No account data is stored. */
    fun scopeKey(skus: Set<String>, playVersion: String, api: Int, locale: String, accountScope: String = ""): String {
        val stable = listOf(accountScope, playVersion, api.toString(), locale, *skus.sorted().toTypedArray()).joinToString("\n")
        return MessageDigest.getInstance("SHA-256").digest(stable.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }

    data class Delta(
        val firstObserved: List<String>,
        val noLongerReturned: List<String>,
        val modified: List<String>,
        val unchanged: Int,
        val skipped: Int,
        val limited: Boolean,
    )

    /** No offer tokens, purchases or account identifiers are retained. */
    fun snapshot(report: GoogleOneQueryReport): Map<String, Map<String, String>> = report.observedOffers(MAX_PRODUCTS).mapValues { (_, offers) ->
        offers.associate { offer ->
            (offer.basePlanId + "/" + (offer.offerId ?: "<base>")) to
                offer.phases.joinToString(";") { phase ->
                    "${phase.micros}/${phase.currencyCode}/${phase.period}/${phase.cycles}"
                }
        }
    }

    fun compare(previous: Map<String, Map<String, String>>, current: GoogleOneQueryReport): Delta {
        val now = snapshot(current)
        val first = now.keys.filter { it !in previous }
        val absent = arrayListOf<String>()
        val modified = arrayListOf<String>()
        var same = 0
        var skipped = 0
        for ((sku, oldOffers) in previous) {
            val outcome = current.outcome(sku)
            when {
                outcome == null || outcome == GoogleOneQueryReport.Outcome.NOT_QUERIED ||
                    outcome == GoogleOneQueryReport.Outcome.QUERY_FAILED -> skipped++

                outcome == GoogleOneQueryReport.Outcome.NOT_RETURNED ||
                    outcome == GoogleOneQueryReport.Outcome.NO_OFFERS -> absent += sku

                now[sku] == null -> skipped++

                // cap reached, cannot assert a change
                now[sku] == oldOffers -> same++

                else -> modified += sku
            }
        }
        return Delta(first, absent, modified, same, skipped, now.size == MAX_PRODUCTS || previous.size == MAX_PRODUCTS)
    }

    fun encode(snapshot: Map<String, Map<String, String>>): String = JSONObject().apply {
        for ((sku, offers) in snapshot) put(sku, JSONObject(offers))
    }.toString()

    fun decode(value: String?): Map<String, Map<String, String>>? = runCatching {
        if (value == null) return null
        val json = JSONObject(value)
        buildMap {
            for (sku in json.keys()) {
                if (size >= MAX_PRODUCTS) break
                val nested = json.getJSONObject(sku)
                put(sku, buildMap { for (key in nested.keys()) put(key, nested.getString(key)) })
            }
        }
    }.getOrNull()
}

internal class GoogleOneSkuDiffHistory(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("maihoku_googleone_sku_diff", Context.MODE_PRIVATE)
    private val app = context.applicationContext

    /** A user-supplied pseudonym, not an account ID or proof of Play's selected account. */
    fun accountScope(): String? = prefs.getString("account_scope", null)?.takeIf { it.matches(Regex("[A-Za-z0-9_-]{1,24}")) }

    fun setAccountScope(label: String): Boolean {
        if (!label.matches(Regex("[A-Za-z0-9_-]{1,24}"))) return false
        if (label == accountScope()) return true
        prefs.edit().putString("account_scope", label).remove("snapshot").remove("scope")
            .remove("last_diff").remove("last_diff_delta")
            .putString("last_diff_kind", "account_changed").apply()
        return true
    }

    fun record(report: GoogleOneQueryReport): GoogleOneSkuDiff.Delta? {
        if (!report.safeForHistory()) return null
        val accountScope = accountScope()
        if (accountScope == null) {
            prefs.edit().remove("snapshot").remove("scope")
                .putString("last_diff_kind", "label_required").remove("last_diff").remove("last_diff_delta")
                .apply()
            return null
        }
        val previous = GoogleOneSkuDiff.decode(prefs.getString("snapshot", null))
        val current = GoogleOneSkuDiff.snapshot(report)
        val scope = GoogleOneSkuDiff.scopeKey(
            report.requestedProductIds(),
            PlayBillingCompatibility.playStoreVersion(app),
            Build.VERSION.SDK_INT,
            Locale.getDefault().toLanguageTag(),
            accountScope,
        )
        val sameScope = prefs.getString("scope", null) == scope
        val delta = if (sameScope) previous?.let { GoogleOneSkuDiff.compare(it, report) } else null
        val kind = when {
            delta != null -> "delta"
            previous != null && !sameScope -> "scope_changed"
            else -> "first_scan"
        }
        val transaction = prefs.edit()
            .putString("snapshot", GoogleOneSkuDiff.encode(current))
            .putString("scope", scope)
            .putString("last_diff_kind", kind)
            .remove("last_diff")
        if (delta != null) {
            val data = JSONObject()
                .put("first", JSONArray(delta.firstObserved))
                .put("missing", JSONArray(delta.noLongerReturned))
                .put("changed", JSONArray(delta.modified))
                .put("unchanged", delta.unchanged)
                .put("skipped", delta.skipped)
                .put("limited", delta.limited)
            transaction.putString("last_diff_delta", data.toString())
        } else {
            transaction.remove("last_diff_delta")
        }
        transaction.apply()
        return delta
    }

    fun lastResult(): String = when (prefs.getString("last_diff_kind", null)) {
        "delta" -> runCatching {
            val data = JSONObject(prefs.getString("last_diff_delta", null) ?: error("No diff data"))
            fun strings(key: String): List<String> {
                val array = data.getJSONArray(key)
                return (0 until array.length()).map(array::getString)
            }
            formatDelta(
                GoogleOneSkuDiff.Delta(
                    strings("first"),
                    strings("missing"),
                    strings("changed"),
                    data.getInt("unchanged"),
                    data.getInt("skipped"),
                    data.getBoolean("limited"),
                ),
            )
        }.getOrElse { text(R.string.googleone_sku_diff_no_comparison) }

        "account_changed" -> text(R.string.googleone_sku_diff_account_changed)

        "label_required" -> text(R.string.googleone_sku_diff_label_required)

        "scope_changed" -> text(R.string.googleone_sku_diff_scope_changed)

        "first_scan" -> text(R.string.googleone_sku_diff_first_scan)

        else -> text(R.string.googleone_sku_diff_no_comparison)
    }

    private fun text(id: Int, vararg args: Any) = ModuleResources.text(app, id, *args)

    private fun formatDelta(delta: GoogleOneSkuDiff.Delta): String = buildString {
        appendLine(text(R.string.googleone_sku_diff_intro))
        appendLine(
            text(
                R.string.googleone_sku_diff_counts,
                delta.firstObserved.size,
                delta.noLongerReturned.size,
                delta.modified.size,
                delta.unchanged,
                delta.skipped,
            ),
        )
        for ((id, items) in listOf(
            R.string.googleone_sku_diff_first to delta.firstObserved,
            R.string.googleone_sku_diff_missing to delta.noLongerReturned,
            R.string.googleone_sku_diff_changed to delta.modified,
        )) {
            if (items.isNotEmpty()) {
                appendLine(
                    text(
                        R.string.googleone_sku_diff_detail,
                        text(id),
                        items.take(30).joinToString() + if (items.size > 30) "…" else "",
                    ),
                )
            }
        }
        if (delta.limited) appendLine(text(R.string.googleone_sku_diff_limited, GoogleOneSkuDiff.MAX_PRODUCTS))
        append(text(R.string.googleone_sku_diff_notice))
    }
}
