package io.github.xiaotong6666.maihoku.features.googleone.query

import android.content.Context
import io.github.xiaotong6666.maihoku.features.googleone.billing.GoogleOnePurchaseBridge
import org.json.JSONArray
import org.json.JSONObject

/** Local order-state comparison. No token, order ID, email, or account identifier is persisted. */
internal object GoogleOneOrderDiff {
    data class Item(
        val products: List<String>,
        val purchasedAt: Long,
        val state: Int,
        val acknowledged: Boolean,
        val autoRenewing: Boolean,
    ) {
        val key: String get() = products.sorted().joinToString(",") + "@" + purchasedAt
    }

    data class Delta(val added: Int, val missing: Int, val changed: Int, val same: Int) {
        val hasChanges: Boolean get() = added != 0 || missing != 0 || changed != 0
    }

    fun compare(previous: List<Item>, current: List<Item>): Delta {
        val old = previous.associateBy(Item::key)
        val next = current.associateBy(Item::key)
        return Delta(
            added = next.keys.count { it !in old },
            missing = old.keys.count { it !in next },
            changed = next.keys.count { it in old && next[it] != old[it] },
            same = next.keys.count { it in old && next[it] == old[it] },
        )
    }

    fun encode(items: List<Item>): String = JSONArray().apply {
        for (item in items.take(64)) {
            put(
                JSONObject()
                    .put("products", JSONArray(item.products.take(10)))
                    .put("at", item.purchasedAt)
                    .put("state", item.state)
                    .put("ack", item.acknowledged)
                    .put("renew", item.autoRenewing),
            )
        }
    }.toString()

    fun decode(data: String?): List<Item>? = runCatching {
        if (data == null) return null
        val array = JSONArray(data)
        buildList {
            for (i in 0 until minOf(array.length(), 64)) {
                val item = array.getJSONObject(i)
                val products = item.getJSONArray("products")
                add(
                    Item(
                        (0 until products.length()).map { products.getString(it) },
                        item.getLong("at"),
                        item.getInt("state"),
                        item.getBoolean("ack"),
                        item.getBoolean("renew"),
                    ),
                )
            }
        }
    }.getOrNull()
}

internal class GoogleOneOrderHistory(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("maihoku_googleone_order_history", Context.MODE_PRIVATE)

    @Synchronized fun record(purchases: List<*>): GoogleOneOrderDiff.Delta? {
        // An unreadable Purchase must not be mistaken for a missing subscription.
        val readable = purchases.map { purchase ->
            GoogleOnePurchaseBridge.read(purchase ?: return null) ?: return null
        }
        val current = readable.filter { it.packageName == GOOGLE_ONE_PACKAGE }.map { purchase ->
            GoogleOneOrderDiff.Item(
                purchase.products.filter { SKU.matches(it) }.distinct().sorted(),
                purchase.purchaseTime,
                purchase.purchaseState,
                purchase.acknowledged,
                purchase.autoRenewing,
            )
        }
        val old = GoogleOneOrderDiff.decode(prefs.getString("snapshot", null))
        val delta = old?.let { GoogleOneOrderDiff.compare(it, current) }
        prefs.edit().putString("snapshot", GoogleOneOrderDiff.encode(current)).apply()
        return delta
    }

    private companion object {
        const val GOOGLE_ONE_PACKAGE = "com.google.android.apps.subscriptions.red"
        val SKU = Regex("g1\\.[A-Za-z0-9._-]{1,127}")
    }
}
