package io.github.xiaotong6666.maihoku.features.billing

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.android.billingclient.api.BillingClient
import com.android.billingclient.api.BillingClientStateListener
import com.android.billingclient.api.BillingResult
import com.android.billingclient.api.PendingPurchasesParams
import com.android.billingclient.api.PurchasesUpdatedListener
import io.github.xiaotong6666.maihoku.BuildConfig
import io.github.xiaotong6666.maihoku.MaiHokuLog
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicBoolean

/** Feature checks use the live Play billing service, not version-number guesses. */
internal object PlayBillingCompatibility {
    private const val PLAY_PACKAGE = "com.android.vending"
    private const val HISTORY_PREFS = "maihoku_play_billing_capabilities"

    /** Local observation history only; not a claim of compatibility with other Play versions. */
    @Synchronized private fun rememberProbe(context: Context, client: BillingClient) {
        val app = context.applicationContext
        val prefs = app.getSharedPreferences(HISTORY_PREFS, Context.MODE_PRIVATE)
        val play = playStoreVersion(app)
        val features = listOf(
            BillingClient.FeatureType.SUBSCRIPTIONS,
            BillingClient.FeatureType.PRODUCT_DETAILS,
            BillingClient.FeatureType.SUBSCRIPTIONS_UPDATE,
        ).joinToString(",") { feature ->
            runCatching { client.isFeatureSupported(feature).responseCode.toString() }.getOrDefault("?")
        }
        val entry = JSONObject().put("api", Build.VERSION.SDK_INT).put("play", play)
            .put("features", features).put("at", System.currentTimeMillis())
        val old = runCatching { JSONArray(prefs.getString("observations", "[]")) }.getOrDefault(JSONArray())
        val items = ArrayList<JSONObject>()
        for (i in 0 until old.length()) {
            val item = old.optJSONObject(i) ?: continue
            if (item.optInt("api") == Build.VERSION.SDK_INT && item.optString("play") == play &&
                item.optString("features") == features
            ) {
                continue
            }
            items += item
        }
        items += entry
        prefs.edit().putString("observations", JSONArray(items.takeLast(12)).toString()).apply()
    }

    fun localHistory(context: Context): String {
        val prefs = context.applicationContext.getSharedPreferences(HISTORY_PREFS, Context.MODE_PRIVATE)
        val rows = runCatching { JSONArray(prefs.getString("observations", "[]")) }.getOrDefault(JSONArray())
        return buildString {
            appendLine("Local Play capability observations: ${rows.length()} (this installation only)")
            for (i in 0 until rows.length()) {
                val entry = rows.optJSONObject(i) ?: continue
                appendLine("API ${entry.optInt("api")}: Play ${entry.optString("play")} / SUBS,DETAILS,UPDATE=${entry.optString("features")}")
            }
            append("Other Play versions or physical devices remain untested until separately probed.")
        }
    }

    fun productDetailsSupported(client: BillingClient): Boolean = runCatching {
        client.isFeatureSupported(BillingClient.FeatureType.PRODUCT_DETAILS).responseCode ==
            BillingClient.BillingResponseCode.OK
    }.getOrDefault(false)

    /** Inspect store metadata even on devices without a running Google One process. */
    fun playStoreVersion(context: Context): String = runCatching {
        @Suppress("DEPRECATION")
        val info = if (Build.VERSION.SDK_INT >= 33) {
            context.packageManager.getPackageInfo(PLAY_PACKAGE, PackageManager.PackageInfoFlags.of(0))
        } else {
            context.packageManager.getPackageInfo(PLAY_PACKAGE, 0)
        }
        val code = if (Build.VERSION.SDK_INT >= 28) {
            info.longVersionCode
        } else {
            @Suppress("DEPRECATION")
            info.versionCode.toLong()
        }
        "${info.versionName ?: "unknown"} ($code)"
    }.getOrDefault("not visible / not installed")

    /** Inspect Play Billing feature support. */
    fun probe(context: Context, onResult: (String) -> Unit) {
        val started = SystemClock.elapsedRealtime()
        val handler = Handler(Looper.getMainLooper())
        val finished = AtomicBoolean(false)
        MaiHokuLog.i(
            "PlayBillingProbe",
            "start api=" + Build.VERSION.SDK_INT +
                " app=" + context.packageName + " playPresent=" + (playStoreVersion(context) != "not visible / not installed"),
        )
        val client = BillingClient.newBuilder(context.applicationContext)
            .setListener(PurchasesUpdatedListener { _, _ -> })
            .enablePendingPurchases(PendingPurchasesParams.newBuilder().enableOneTimeProducts().build())
            .build()
        fun complete(message: String) {
            if (!finished.compareAndSet(false, true)) return
            MaiHokuLog.i(
                "PlayBillingProbe",
                "complete elapsedMs=" +
                    (SystemClock.elapsedRealtime() - started) + " result=" +
                    when {
                        message.startsWith("Billing setup response:") -> "SETUP"
                        message.contains("timed out") -> "TIMEOUT"
                        message.contains("disconnected") -> "DISCONNECTED"
                        else -> "ERROR"
                    },
            )
            handler.post {
                handler.removeCallbacksAndMessages(null)
                runCatching { client.endConnection() }
                onResult(message)
            }
        }
        handler.postDelayed({ complete("Play Billing connection timed out.") }, 15_000)
        try {
            client.startConnection(object : BillingClientStateListener {
                override fun onBillingServiceDisconnected() {
                    MaiHokuLog.w("PlayBillingProbe", "service_disconnected")
                    complete("Play Billing service disconnected; retry the capability check.")
                }

                override fun onBillingSetupFinished(result: BillingResult) {
                    if (finished.get()) return
                    MaiHokuLog.i(
                        "PlayBillingProbe",
                        "setup_response code=" + result.responseCode +
                            " elapsedMs=" + (SystemClock.elapsedRealtime() - started),
                    )
                    val header = "Billing setup response: ${result.responseCode}\n"
                    complete(
                        header + if (result.responseCode == BillingClient.BillingResponseCode.OK) {
                            runCatching { rememberProbe(context, client) }
                            report(context, client) + "\n\n" + localHistory(context)
                        } else {
                            "Play Store: ${playStoreVersion(context)}\nFeature support unavailable without a Billing connection."
                        },
                    )
                }
            })
        } catch (error: Exception) {
            complete("Play Billing connection error: ${error.javaClass.simpleName}")
        }
    }

    fun report(context: Context, client: BillingClient): String = buildString {
        appendLine("Android API: ${Build.VERSION.SDK_INT}")
        appendLine("Billing library: ${BuildConfig.PLAY_BILLING_LIBRARY_VERSION}")
        val playVersion = playStoreVersion(context)
        appendLine("Play Store: $playVersion")
        for ((label, feature) in listOf(
            "Subscriptions" to BillingClient.FeatureType.SUBSCRIPTIONS,
            "ProductDetails" to BillingClient.FeatureType.PRODUCT_DETAILS,
            "Subscription update" to BillingClient.FeatureType.SUBSCRIPTIONS_UPDATE,
        )) {
            val code = runCatching { client.isFeatureSupported(feature).responseCode }.getOrNull()
            appendLine("$label: ${code?.toString() ?: "unavailable"}${if (code == BillingClient.BillingResponseCode.OK) " (supported)" else " (not confirmed)"}")
        }
        append("Feature checks for the current Play service.")
    }
}
