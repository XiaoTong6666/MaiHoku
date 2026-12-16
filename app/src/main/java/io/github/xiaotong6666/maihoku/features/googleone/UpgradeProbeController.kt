package io.github.xiaotong6666.maihoku.features.googleone

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import com.android.billingclient.api.BillingClient
import com.android.billingclient.api.BillingClientStateListener
import com.android.billingclient.api.BillingFlowParams
import com.android.billingclient.api.BillingResult
import com.android.billingclient.api.PendingPurchasesParams
import com.android.billingclient.api.ProductDetails
import com.android.billingclient.api.Purchase
import com.android.billingclient.api.QueryProductDetailsParams
import com.android.billingclient.api.QueryPurchasesParams
import io.github.xiaotong6666.maihoku.R
import io.github.xiaotong6666.maihoku.features.billing.BillingDiagnostics
import io.github.xiaotong6666.maihoku.features.googleone.billing.GoogleOneReplacementPolicy
import io.github.xiaotong6666.maihoku.hook.ModuleResources
import java.lang.ref.WeakReference
import java.util.concurrent.atomic.AtomicBoolean

/** Native implementation of the archived upgrade-checkout probe. */
internal class UpgradeProbeController(activity: Activity) {
    private val activityRef = WeakReference(activity)
    private val journal = UpgradeProbeJournal(activity.applicationContext)
    private val handler = Handler(Looper.getMainLooper())
    private var client: BillingClient? = null
    private var running = false
    private var observing = false
    private var hostPaused = false
    private var activeArmId: String? = null
    private var generation = 0
    private val bridge = Uri.parse("content://io.github.xiaotong6666.maihoku.upgradeprobe")

    private fun label(id: Int, vararg args: Any): String = activityRef.get()?.let { ModuleResources.text(it, id, *args) }.orEmpty()
    private fun ui(block: (Activity) -> Unit) {
        val target = activityRef.get() ?: return
        target.runOnUiThread { if (!target.isFinishing && !target.isDestroyed) block(target) }
    }

    private fun overview(): String = buildString {
        val integrity = journal.integrity()
        appendLine(label(R.string.googleone_probe_overview_progress, journal.results.size, journal.candidates.size, journal.mode))
        appendLine(
            label(
                if (journal.sourceMode == UpgradeProbeJournal.SourceMode.UPGRADE) {
                    R.string.googleone_probe_source_upgrade
                } else {
                    R.string.googleone_probe_source_ordinary
                },
            ),
        )
        if (!integrity.consistent) {
            appendLine(label(R.string.googleone_probe_journal_inconsistent))
        }
        journal.pending?.let {
            appendLine(
                label(
                    R.string.googleone_probe_overview_pending,
                    it.sku,
                    label(if (it.launchedAt > 0) R.string.googleone_probe_overview_checkout else R.string.googleone_probe_overview_query),
                ),
            )
        }
        for (item in journal.results.takeLast(7)) {
            appendLine(
                if (item.code == null) {
                    label(R.string.googleone_probe_overview_record, item.sku, item.status)
                } else {
                    label(R.string.googleone_probe_overview_record_code, item.sku, item.status, item.code)
                },
            )
        }
        if (integrity.complete) {
            appendLine(label(R.string.googleone_probe_overview_complete))
        }
    }

    fun show(): Unit = ui { activity ->
        val pending = journal.pending
        AlertDialog.Builder(activity)
            .setTitle(label(R.string.googleone_probe_title))
            .setMessage(overview() + "\n" + label(R.string.googleone_probe_intro))
            .setNegativeButton(label(R.string.googleone_close), null)
            .setNeutralButton(label(R.string.googleone_probe_more)) { _, _ ->
                showMoreActions()
            }
            .setPositiveButton(
                label(if (pending != null) R.string.googleone_probe_record else R.string.googleone_probe_next),
            ) { _, _ ->
                when {
                    pending != null -> recordPending()
                    journal.results.isEmpty() -> chooseMode()
                    else -> next()
                }
            }
            .show()
    }

    private fun showMoreActions(): Unit = ui { activity ->
        val options = arrayOf(
            label(R.string.googleone_probe_copy),
            label(R.string.googleone_probe_reset),
            label(R.string.googleone_probe_accessibility),
        )
        AlertDialog.Builder(activity)
            .setTitle(label(R.string.googleone_probe_more))
            .setItems(options) { _, choice ->
                when (choice) {
                    0 -> {
                        val clipboard = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        clipboard.setPrimaryClip(
                            ClipData.newPlainText(label(R.string.googleone_probe_copy_label), journal.report()),
                        )
                    }

                    1 -> AlertDialog.Builder(activity)
                        .setMessage(label(R.string.googleone_probe_reset_confirm))
                        .setNegativeButton(label(R.string.googleone_cancel), null)
                        .setPositiveButton(label(R.string.googleone_ok)) { _, _ ->
                            stop()
                            journal.reset()
                            show()
                        }.show()

                    2 -> activity.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                }
            }
            .setNegativeButton(label(R.string.googleone_close), null)
            .show()
    }

    private fun chooseMode(): Unit = ui { activity ->
        val modes = arrayOf(
            label(R.string.googleone_probe_mode_1),
            label(R.string.googleone_probe_mode_2),
            label(R.string.googleone_probe_mode_3),
            label(R.string.googleone_probe_mode_4),
            label(R.string.googleone_probe_mode_5),
        )
        AlertDialog.Builder(activity).setTitle(label(R.string.googleone_probe_choose_mode))
            .setSingleChoiceItems(modes, journal.mode - 1) { dialog, index ->
                dialog.dismiss()
                journal.mode = index + 1
                next()
            }.setNegativeButton(label(R.string.googleone_cancel), null)
            .show()
    }

    private fun next() {
        if (!journal.integrity().consistent) {
            ui { activity ->
                AlertDialog.Builder(activity)
                    .setMessage(label(R.string.googleone_probe_journal_inconsistent))
                    .setPositiveButton(label(R.string.googleone_ok), null)
                    .show()
            }
            return
        }
        val sku = journal.next ?: run {
            return show()
        }
        if (running || journal.pending != null) return
        val activity = activityRef.get() ?: return
        stop()
        running = true
        val current = ++generation
        handler.postDelayed({
            if (current == generation && running && journal.pending == null) {
                failSetup(null, label(R.string.googleone_probe_timeout))
            }
        }, 25_000L)
        try {
            val billing = BillingClient.newBuilder(activity.applicationContext)
                .setListener { response, purchases ->
                    if (current == generation) {
                        BillingDiagnostics.event(
                            "UpgradeProbe",
                            "purchase_callback",
                            "code=${response.responseCode} purchases=${purchases?.size ?: 0}",
                        )
                    }
                }
                .enablePendingPurchases(PendingPurchasesParams.newBuilder().enableOneTimeProducts().build())
                .enableAutoServiceReconnection()
                .build()
            client = billing
            billing.startConnection(object : BillingClientStateListener {
                override fun onBillingSetupFinished(result: BillingResult) {
                    if (current != generation) return
                    if (result.responseCode == BillingClient.BillingResponseCode.OK) {
                        if (journal.sourceMode == UpgradeProbeJournal.SourceMode.ORDINARY) {
                            querySku(billing, sku, null, current)
                        } else {
                            readSubscription(billing, sku, current)
                        }
                    } else {
                        failSetup(result.responseCode, result.debugMessage)
                    }
                }
                override fun onBillingServiceDisconnected() {
                    if (current == generation) failSetup(BillingClient.BillingResponseCode.SERVICE_DISCONNECTED, label(R.string.googleone_probe_disconnected))
                }
            })
        } catch (error: Exception) {
            failSetup(null, error.javaClass.simpleName)
        }
    }

    private fun readSubscription(billing: BillingClient, sku: String, current: Int) {
        val params = QueryPurchasesParams.newBuilder().setProductType(BillingClient.ProductType.SUBS).build()
        try {
            billing.queryPurchasesAsync(params) { response, purchases ->
                if (current != generation) return@queryPurchasesAsync
                if (response.responseCode != BillingClient.BillingResponseCode.OK) {
                    failSetup(response.responseCode, response.debugMessage)
                    return@queryPurchasesAsync
                }
                val returned = purchases.orEmpty()
                BillingDiagnostics.event(
                    "UpgradeProbe",
                    "query_purchases",
                    "code=${response.responseCode} count=${returned.size} " +
                        returned.joinToString(prefix = "[", postfix = "]", separator = "; ") {
                            "products=${it.products.joinToString(",")} " +
                                "state=${it.purchaseState} ack=${it.isAcknowledged} " +
                                "package=${it.packageName} autoRenew=${it.isAutoRenewing}"
                        },
                )
                val options = returned.filter(GoogleOneReplacementPolicy::isReplaceable)
                if (options.isEmpty()) {
                    if (returned.isEmpty() && journal.results.isEmpty()) {
                        showNoPlayPurchaseFallback(billing, sku, current)
                    } else {
                        failSetup(null, label(R.string.googleone_probe_no_purchase))
                    }
                    return@queryPurchasesAsync
                }
                ui { activity ->
                    if (current != generation) return@ui
                    val original = options.firstOrNull { journal.matchesSource(it.purchaseToken) }
                    if (original != null) {
                        querySku(billing, sku, original, current)
                    } else if (journal.results.isNotEmpty()) {
                        failSetup(null, label(R.string.googleone_probe_purchase_changed))
                    } else if (options.size == 1) {
                        querySku(billing, sku, options.first(), current)
                    } else {
                        AlertDialog.Builder(activity)
                            .setTitle(label(R.string.googleone_probe_select_purchase))
                            .setItems(options.map { it.products.joinToString(", ") }.toTypedArray()) { _, selected ->
                                querySku(billing, sku, options[selected], current)
                            }.setNegativeButton(label(R.string.googleone_cancel)) { _, _ -> stop() }
                            .setOnCancelListener { stop() }.show()
                    }
                }
            }
        } catch (error: Exception) {
            failSetup(null, error.javaClass.simpleName)
        }
    }

    private fun showNoPlayPurchaseFallback(billing: BillingClient, sku: String, current: Int) = ui { activity ->
        AlertDialog.Builder(activity)
            .setTitle(label(R.string.googleone_probe_no_play_purchase_title))
            .setMessage(label(R.string.googleone_probe_no_play_purchase_message))
            .setNegativeButton(label(R.string.googleone_close)) { _, _ -> stop() }
            .setNeutralButton(label(R.string.googleone_probe_open_play_subscriptions)) { _, _ ->
                stop()
                runCatching {
                    activity.startActivity(
                        Intent(
                            Intent.ACTION_VIEW,
                            Uri.parse("https://play.google.com/store/account/subscriptions"),
                        ),
                    )
                }
            }
            .setPositiveButton(label(R.string.googleone_probe_use_ordinary_checkout)) { _, _ ->
                if (current != generation) return@setPositiveButton
                journal.sourceMode = UpgradeProbeJournal.SourceMode.ORDINARY
                querySku(billing, sku, null, current)
            }
            .setOnCancelListener { stop() }
            .show()
    }

    private fun failSetup(code: Int?, detail: String) {
        stop()
        ui { activity ->
            AlertDialog.Builder(activity)
                .setTitle(label(R.string.googleone_probe_title))
                .setMessage(
                    label(
                        R.string.googleone_probe_failure_summary,
                        code?.toString() ?: label(R.string.googleone_probe_exception_name),
                        detail.take(120),
                    ),
                )
                .setPositiveButton(label(R.string.googleone_ok), null).show()
        }
    }

    private fun querySku(billing: BillingClient, sku: String, previous: Purchase?, current: Int) {
        if (!running) return
        if (previous != null && !journal.acceptSource(previous.purchaseToken)) {
            failSetup(null, label(R.string.googleone_probe_purchase_changed))
            return
        }
        if (!journal.begin(sku)) {
            failSetup(null, label(R.string.googleone_probe_attempt_unavailable))
            return
        }
        val query = QueryProductDetailsParams.newBuilder().setProductList(
            listOf(
                QueryProductDetailsParams.Product.newBuilder()
                    .setProductId(sku).setProductType(BillingClient.ProductType.SUBS).build(),
            ),
        ).build()
        val done = AtomicBoolean()
        val timeout = Runnable {
            if (done.compareAndSet(false, true)) finish(sku, "EXC", null, label(R.string.googleone_probe_query_timeout))
        }
        handler.postDelayed(timeout, 20_000L)
        try {
            billing.queryProductDetailsAsync(query) { response, result ->
                if (!done.compareAndSet(false, true)) return@queryProductDetailsAsync
                handler.removeCallbacks(timeout)
                if (current != generation) return@queryProductDetailsAsync
                val product = result.productDetailsList.firstOrNull { it.productId == sku }
                if (response.responseCode != BillingClient.BillingResponseCode.OK || product == null) {
                    finish(sku, "NOPROD", response.responseCode, response.debugMessage)
                    return@queryProductDetailsAsync
                }
                val offer = product.subscriptionOfferDetails?.firstOrNull()
                if (offer == null || offer.offerToken.isBlank()) {
                    finish(sku, "NOOFFER", response.responseCode, label(R.string.googleone_probe_no_subscription_offer))
                    return@queryProductDetailsAsync
                }
                ui { activity ->
                    if (current == generation) launch(billing, sku, previous, product, offer, activity)
                }
            }
        } catch (error: Exception) {
            if (done.compareAndSet(false, true)) {
                handler.removeCallbacks(timeout)
                finish(sku, "EXC", null, error.javaClass.simpleName)
            }
        }
    }

    private fun launch(
        billing: BillingClient,
        sku: String,
        previous: Purchase?,
        product: ProductDetails,
        offer: ProductDetails.SubscriptionOfferDetails,
        activity: Activity,
    ) {
        if (activity.isFinishing || activity.isDestroyed) return finish(sku, "NOACT", null, label(R.string.googleone_probe_no_activity))
        try {
            val entry = BillingFlowParams.ProductDetailsParams.newBuilder()
                .setProductDetails(product).setOfferToken(offer.offerToken).build()
            val flowBuilder = BillingFlowParams.newBuilder().setProductDetailsParamsList(listOf(entry))
            if (previous != null) {
                val replacement = BillingFlowParams.SubscriptionUpdateParams.newBuilder()
                    .setOldPurchaseToken(previous.purchaseToken)
                    .setSubscriptionReplacementMode(replacementMode(journal.mode)).build()
                flowBuilder.setSubscriptionUpdateParams(replacement)
            }
            val flow = flowBuilder.build()
            val id = journal.pending?.id.orEmpty()
            val armed = runCatching {
                activity.contentResolver.call(bridge, "observe", id, null)
                    ?.getBoolean("armed") == true
            }.getOrDefault(false)
            if (armed) activeArmId = id
            if (!journal.markLaunched(sku)) return finish(sku, "EXC", null, label(R.string.googleone_probe_attempt_state_unavailable))
            hostPaused = false
            val response = billing.launchBillingFlow(activity, flow)
            running = false
            if (response.responseCode != BillingClient.BillingResponseCode.OK) {
                finish(sku, "NOLAUNCH", response.responseCode, response.debugMessage)
            }
        } catch (error: Exception) {
            finish(sku, "EXC", null, error.javaClass.simpleName)
        }
    }

    private fun finish(sku: String, status: String, code: Int?, detail: String) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            handler.post { finish(sku, status, code, detail) }
            return
        }
        if (!journal.finish(sku, status, code, detail)) return
        stop()
        show()
    }

    fun onPause() {
        hostPaused = true
    }

    fun onResume() {
        val pending = journal.pending
        if (pending == null) return
        if (pending.launchedAt == 0L) {
            if (!running) finish(pending.sku, "INTERRUPTED", null, label(R.string.googleone_probe_query_interrupted))
            return
        }
        if (running || observing) return
        val hadPaused = hostPaused
        hostPaused = false
        if (hadPaused) recordPending()
    }

    private fun recordPending() {
        val pending = journal.pending ?: return
        if (pending.launchedAt == 0L) return
        if (observing) return
        observing = true
        handler.postDelayed({
            val ctx = activityRef.get()?.applicationContext
            Thread {
                val bundle = runCatching { ctx?.contentResolver?.call(bridge, "peek", pending.id, null) }.getOrNull()
                handler.post {
                    observing = false
                    if (journal.pending?.id != pending.id) return@post
                    val valid = bundle?.getBoolean("found") == true &&
                        bundle.getString("id") == pending.id &&
                        bundle.getLong("at") >= pending.startedAt
                    val status = if (valid) bundle?.getString("status").orEmpty() else "SILENT"
                    val observedDetail = if (valid) {
                        bundle?.getString("price").orEmpty().ifBlank { label(R.string.googleone_probe_observation_seen) }
                    } else {
                        label(R.string.googleone_probe_observation_missing)
                    }
                    val detail = if (journal.sourceMode == UpgradeProbeJournal.SourceMode.ORDINARY) {
                        label(R.string.googleone_probe_ordinary_detail, observedDetail)
                    } else {
                        observedDetail
                    }
                    finish(pending.sku, status, if (valid) 0 else null, detail)
                }
            }.start()
        }, 500L)
    }

    internal companion object {
        fun replacementMode(selection: Int): Int = when (selection) {
            1 -> BillingFlowParams.SubscriptionUpdateParams.ReplacementMode.WITH_TIME_PRORATION
            2 -> BillingFlowParams.SubscriptionUpdateParams.ReplacementMode.CHARGE_PRORATED_PRICE
            3 -> BillingFlowParams.SubscriptionUpdateParams.ReplacementMode.WITHOUT_PRORATION
            4 -> BillingFlowParams.SubscriptionUpdateParams.ReplacementMode.DEFERRED
            5 -> BillingFlowParams.SubscriptionUpdateParams.ReplacementMode.CHARGE_FULL_PRICE
            else -> throw IllegalArgumentException("Unknown upgrade probe mode: $selection")
        }
    }

    fun stop() {
        generation++
        running = false
        val id = activeArmId ?: journal.pending?.id.orEmpty()
        activeArmId = null
        if (id.isNotBlank()) {
            activityRef.get()?.let {
                runCatching { it.contentResolver.call(bridge, "disarm", id, null) }
            }
        }
        client?.endConnection()
        client = null
    }
}
