package io.github.xiaotong6666.maihoku.features.googleone.query

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** Billing event timeline. */
internal class GoogleOnePurchaseTrace(context: Context) {
    data class Event(
        val at: Long,
        val stage: String,
        val code: Int?,
        val products: List<String>,
        val count: Int?,
        val request: Int? = null,
        val state: String? = null,
        val elapsedMs: Long? = null,
    )

    private val prefs = context.applicationContext.getSharedPreferences("maihoku_googleone_trace", Context.MODE_PRIVATE)

    @Synchronized fun record(
        stage: String,
        code: Int? = null,
        products: List<String> = emptyList(),
        count: Int? = null,
        request: Int? = null,
        state: String? = null,
        elapsedMs: Long? = null,
    ) {
        val event = Event(
            System.currentTimeMillis(),
            stage.take(48),
            code,
            products.filter { SKU_PATTERN.matches(it) }.distinct().take(20),
            count,
            request,
            state,
            elapsedMs,
        )
        prefs.edit().putString(KEY, encode(load().takeLast(MAX_EVENTS - 1) + event)).apply()
    }

    @Synchronized fun events(): List<Event> = load()

    @Synchronized fun clear() {
        prefs.edit().remove(KEY).apply()
    }

    private fun load(): List<Event> = runCatching {
        val data = JSONArray(prefs.getString(KEY, "[]"))
        buildList {
            for (i in 0 until data.length()) {
                val item = data.getJSONObject(i)
                val products = item.optJSONArray("products")
                add(
                    Event(
                        item.getLong("at"),
                        item.getString("stage"),
                        if (item.isNull("code")) null else item.getInt("code"),
                        buildList {
                            if (products != null) for (j in 0 until products.length()) add(products.getString(j))
                        },
                        if (item.isNull("count")) null else item.getInt("count"),
                        if (item.has("request") && !item.isNull("request")) item.getInt("request") else null,
                        if (item.has("state") && !item.isNull("state")) item.getString("state") else null,
                        if (item.has("elapsed_ms") && !item.isNull("elapsed_ms")) item.getLong("elapsed_ms") else null,
                    ),
                )
            }
        }
    }.getOrDefault(emptyList())

    private fun encode(events: List<Event>): String = JSONArray().apply {
        for (event in events) {
            put(
                JSONObject()
                    .put("at", event.at)
                    .put("stage", event.stage)
                    .put("code", event.code ?: JSONObject.NULL)
                    .put("products", JSONArray(event.products))
                    .put("count", event.count ?: JSONObject.NULL)
                    .put("request", event.request ?: JSONObject.NULL)
                    .put("state", event.state ?: JSONObject.NULL)
                    .put("elapsed_ms", event.elapsedMs ?: JSONObject.NULL),
            )
        }
    }.toString()

    private companion object {
        const val KEY = "events"
        const val MAX_EVENTS = 64
        val SKU_PATTERN = Regex("g1\\.[A-Za-z0-9._-]{1,127}")
    }
}
