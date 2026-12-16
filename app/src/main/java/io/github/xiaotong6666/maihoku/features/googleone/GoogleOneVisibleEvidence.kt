package io.github.xiaotong6666.maihoku.features.googleone

import android.app.Activity
import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject

/** Retains only plan/storage/benefit labels visibly rendered by Google One. */
internal object GoogleOneVisibleEvidence {
    data class Snapshot(
        val at: Long,
        val plan: List<String>,
        val storage: List<String>,
        val benefits: List<String>,
    )

    private val storageAmount = Regex("""(?i)\b\d+(?:\.\d+)?\s*(?:GB|TB)\b""")

    fun collect(activity: Activity): Snapshot {
        val labels = arrayListOf<String>()
        fun add(value: CharSequence?) {
            val text = value?.toString()?.replace(Regex("""\s+"""), " ")?.trim().orEmpty()
            if (text.isNotBlank() && text.length <= 180 && text !in labels && labels.size < 160) labels += text
        }
        fun visit(view: View, depth: Int) {
            if (depth > 20 || labels.size >= 120) return
            if (view is TextView) add(view.text)
            add(view.contentDescription)
            if (view is ViewGroup) {
                for (i in 0 until view.childCount) visit(view.getChildAt(i), depth + 1)
            }
        }
        activity.window?.decorView?.let { visit(it, 0) }
        return fromLabels(labels)
    }

    fun fromLabels(labels: List<String>, at: Long = System.currentTimeMillis()): Snapshot {
        val distinct = labels.distinct()
        val plan = arrayListOf<String>()
        distinct.filterTo(plan) {
            val s = it.lowercase()
            "current plan" in s || "当前方案" in it || "google ai pro" in s || "google ai ultra" in s
        }
        val planHeading = distinct.indexOfFirst {
            val s = it.lowercase()
            "current plan" in s || "当前方案" in it
        }
        if (planHeading >= 0) {
            distinct.drop(planHeading + 1).take(6).filterTo(plan) {
                val s = it.lowercase()
                s.startsWith("google ai") ||
                    s == "pro" ||
                    s == "ultra" ||
                    storageAmount.containsMatchIn(it)
            }
        }
        return Snapshot(
            at,
            plan.distinct().take(8),
            distinct.filter {
                val s = it.lowercase()
                "storage" in s || "存储" in it || storageAmount.containsMatchIn(it)
            }.take(8),
            distinct.filter {
                val s = it.lowercase()
                "benefit" in s || "perk" in s || "福利" in it
            }.take(8),
        )
    }

    fun record(context: Context, snapshot: Snapshot) {
        val prefs = context.applicationContext.getSharedPreferences("maihoku_googleone_visible_evidence", Context.MODE_PRIVATE)
        val merged = merge(load(context), snapshot)
        prefs.edit().putString("snapshot", encode(merged)).apply()
    }

    fun load(context: Context): Snapshot? = runCatching {
        val prefs = context.applicationContext.getSharedPreferences("maihoku_googleone_visible_evidence", Context.MODE_PRIVATE)
        decode(prefs.getString("snapshot", null))
    }.getOrNull()

    private fun merge(previous: Snapshot?, current: Snapshot): Snapshot = Snapshot(
        current.at,
        (previous?.plan.orEmpty() + current.plan).distinct().takeLast(8),
        (previous?.storage.orEmpty() + current.storage).distinct().takeLast(8),
        (previous?.benefits.orEmpty() + current.benefits).distinct().takeLast(8),
    )

    private fun encode(snapshot: Snapshot): String = JSONObject()
        .put("at", snapshot.at)
        .put("plan", JSONArray(snapshot.plan))
        .put("storage", JSONArray(snapshot.storage))
        .put("benefits", JSONArray(snapshot.benefits))
        .toString()

    private fun decode(raw: String?): Snapshot? {
        if (raw == null) return null
        val root = JSONObject(raw)
        fun values(name: String): List<String> {
            val array = root.optJSONArray(name) ?: return emptyList()
            return (0 until minOf(array.length(), 8)).map { array.optString(it) }.filter(String::isNotBlank)
        }
        return Snapshot(root.optLong("at"), values("plan"), values("storage"), values("benefits"))
    }
}
