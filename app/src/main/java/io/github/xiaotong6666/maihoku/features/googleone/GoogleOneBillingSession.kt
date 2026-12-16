package io.github.xiaotong6666.maihoku.features.googleone

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.InputType
import android.widget.EditText
import android.widget.Toast
import com.android.billingclient.api.BillingClient
import com.android.billingclient.api.BillingClientStateListener
import com.android.billingclient.api.BillingFlowParams
import com.android.billingclient.api.BillingResult
import com.android.billingclient.api.PendingPurchasesParams
import com.android.billingclient.api.ProductDetails
import com.android.billingclient.api.ProductDetailsResponseListener
import com.android.billingclient.api.Purchase
import com.android.billingclient.api.PurchasesUpdatedListener
import com.android.billingclient.api.QueryProductDetailsParams
import com.android.billingclient.api.QueryPurchasesParams
import io.github.xiaotong6666.maihoku.R
import io.github.xiaotong6666.maihoku.features.billing.BillingDiagnostics
import io.github.xiaotong6666.maihoku.features.billing.PlayBillingCompatibility
import io.github.xiaotong6666.maihoku.features.googleone.account.GoogleOneAccountHint
import io.github.xiaotong6666.maihoku.features.googleone.billing.GoogleOneOffer
import io.github.xiaotong6666.maihoku.features.googleone.billing.GoogleOneReplacementPolicy
import io.github.xiaotong6666.maihoku.features.googleone.billing.OfferPhase
import io.github.xiaotong6666.maihoku.features.googleone.billing.OfferPricing
import io.github.xiaotong6666.maihoku.features.googleone.catalog.GoogleOneCatalogMenus
import io.github.xiaotong6666.maihoku.features.googleone.catalog.GoogleOneOfferMenus
import io.github.xiaotong6666.maihoku.features.googleone.catalog.GoogleOneSkuCatalog
import io.github.xiaotong6666.maihoku.features.googleone.catalog.GoogleOneSkuDiscovery
import io.github.xiaotong6666.maihoku.features.googleone.catalog.GoogleOneSkuParser
import io.github.xiaotong6666.maihoku.features.googleone.query.GoogleOneDiagnosticsUi
import io.github.xiaotong6666.maihoku.features.googleone.query.GoogleOneFoundSkuCache
import io.github.xiaotong6666.maihoku.features.googleone.query.GoogleOneProductQueryRunner
import io.github.xiaotong6666.maihoku.features.googleone.query.GoogleOnePurchaseFlow
import io.github.xiaotong6666.maihoku.features.googleone.query.GoogleOnePurchaseTrace
import io.github.xiaotong6666.maihoku.features.googleone.query.GoogleOneQueryReport
import io.github.xiaotong6666.maihoku.features.googleone.query.GoogleOneSkuDiffHistory
import io.github.xiaotong6666.maihoku.features.playstore.PlayEnvironmentInspector
import io.github.xiaotong6666.maihoku.hook.ModuleResources
import java.lang.ref.WeakReference
import io.github.xiaotong6666.maihoku.MaiHokuLog as Log

/** Activity-bound Billing client; all purchases require manual confirmation. */
internal class GoogleOneBillingSession(activity: Activity) : GoogleOneSessionAccess {
    private val activityRef = WeakReference(activity)
    override val activity: Activity? get() = activityRef.get()
    override val billing: BillingClient? get() = client
    private val foundSkuCache = GoogleOneFoundSkuCache(activity.applicationContext)
    private val purchaseTrace = GoogleOnePurchaseTrace(activity.applicationContext)
    private val diagnosticsUi = GoogleOneDiagnosticsUi(this)
    private var purchaseFlow = GoogleOnePurchaseFlow()
    private var checkoutStartedAt = 0L
    private var lastResumeReconciliation = 0L
    private val upgradeProbeController = UpgradeProbeController(activity)
    private val planA = GoogleOnePlanAController(this, activity.applicationContext)
    private val manualTrials = GoogleOneManualTrialController(this, activity.applicationContext)
    private val multiItemCheckout = GoogleOneMultiItemCheckoutController(this)
    private val skuDiffHistory = GoogleOneSkuDiffHistory(activity.applicationContext)
    private val subscriptions = GoogleOneSubscriptionController(this, activity.applicationContext, purchaseTrace)
    private val offerMenus = GoogleOneOfferMenus(
        this,
        getProductCount = { lastQueryReport?.summaryCounts()?.returned ?: 0 },
        onMultiCartCheckout = { id, selected, rules, stage ->
            multiItemCheckout.launch(id, selected, rules, stage)
        },
        onManualTrialStage = { activity, id, offers -> manualTrials.show(activity, id, offers) },
        onSubscriptionActions = { activity, id, offer -> subscriptions.showSubscriptionActions(activity, id, offer) },
    )
    private val catalogMenus = GoogleOneCatalogMenus(
        foundSkuCache,
        skuDiffHistory,
        onQuery = { ids, profile -> query(ids, profile) },
        onNotice = { id -> notice(id) },
    )
    private var client: BillingClient? = null
    private var productQuery: GoogleOneProductQueryRunner? = null

    @Volatile private var requestId = 0

    @Volatile private var closed = false
    private var lastQueryReport: GoogleOneQueryReport? = null
    private var activeQueryReportId: Int? = null
    private var queryProgressDialog: AlertDialog? = null
    private var multiCheckoutInFlight = false
    private val uiHandler = Handler(Looper.getMainLooper())

    init {
        GoogleOneAccountHint.load(activity.applicationContext)
    }

    private fun offerFrom(product: ProductDetails, offer: ProductDetails.SubscriptionOfferDetails): GoogleOneOffer = GoogleOneOffer.from(product, offer)

    fun showMenu() {
        val activity = activityRef.get() ?: return
        if (closed || activity.isFinishing || activity.isDestroyed) return
        if (GoogleOneAccountHint.selectedAccount != null) {
            GoogleOneAccountHint.googleAccounts(activity)?.let { accounts ->
                clearUnavailableAccount(activity, accounts)
            }
        }
        val entries: List<Pair<String, () -> Unit>> = listOf(
            text(activity, R.string.googleone_menu_default, GoogleOneSkuCatalog.defaultProducts.size) to
                { query(GoogleOneSkuCatalog.defaultProducts) },
            text(activity, R.string.googleone_menu_custom) to
                { catalogMenus.showSkuInput(activity) },
            text(activity, R.string.googleone_menu_scan) to
                { catalogMenus.showSkuScanMenu(activity) },
            text(activity, R.string.googleone_menu_paid_presets) to
                { catalogMenus.showPaidPresets(activity) },
            text(activity, R.string.googleone_menu_cached_skus) to
                { catalogMenus.showCachedSkuFilters(activity) },
            text(activity, R.string.googleone_menu_sku_diff) to
                { catalogMenus.showSkuDiff(activity) },
            text(activity, R.string.googleone_menu_report) to
                { showReport(activity) },
            text(activity, R.string.googleone_menu_status) to
                { subscriptions.showSubscriptionStatus() },
            text(activity, R.string.googleone_entitlement_verification_title) to
                { subscriptions.showEntitlementVerification() },
            text(activity, R.string.googleone_menu_play_subscriptions) to
                { openPlaySubscriptions(activity) },
            text(activity, R.string.googleone_menu_account, accountSummary(activity)) to
                { showAccountPicker(activity) },
            text(activity, R.string.googleone_menu_plan_a) to
                { planA.showPlanAPreview() },
            text(activity, R.string.googleone_probe_title) to
                { upgradeProbeController.show() },
            text(activity, R.string.googleone_menu_trace) to
                { diagnosticsUi.showPurchaseTrace(activity, purchaseTrace) },
            text(activity, R.string.googleone_menu_play_diagnostics) to
                { openPlayDiagnostics(activity) },
            text(activity, R.string.googleone_menu_compatibility) to
                { showPlayCompatibility() },
            text(activity, R.string.googleone_readonly_tools_title) to
                { showReadOnlyTools(activity) },
        )
        AlertDialog.Builder(activity)
            .setTitle(text(activity, R.string.googleone_menu_title))
            .setItems(entries.map { it.first }.toTypedArray()) { _, index ->
                entries[index].second()
            }
            .setNegativeButton(text(activity, R.string.googleone_cancel), null)
            .show()
    }

    /** Short description of the account that offers and checkout will use. */
    private fun accountSummary(activity: Activity): String {
        GoogleOneAccountHint.selectedAccount?.let { return it }
        val observed = GoogleOneAccountHint.observedAccount
            ?: return text(activity, R.string.googleone_account_auto_pending_short)
        return text(activity, R.string.googleone_account_auto_short, observed)
    }

    private fun clearUnavailableAccount(activity: Activity, accounts: List<String>): Boolean {
        if (!GoogleOneAccountHint.clearUnavailableSelection(activity, accounts)) return false
        notice(R.string.googleone_account_selection_unavailable)
        return true
    }

    private fun showAccountPicker(activity: Activity) {
        val accounts = GoogleOneAccountHint.googleAccounts(activity) ?: run {
            notice(R.string.googleone_account_list_failed)
            return
        }
        clearUnavailableAccount(activity, accounts)
        val observed = GoogleOneAccountHint.observedAccount
        val autoLabel = if (observed != null) {
            text(activity, R.string.googleone_account_auto_detected, observed)
        } else {
            text(activity, R.string.googleone_account_auto_pending)
        }
        val entries = (listOf(autoLabel) + accounts).toTypedArray()
        val selected = GoogleOneAccountHint.selectedAccount
        val checked = if (selected == null) 0 else accounts.indexOf(selected).let { if (it < 0) 0 else it + 1 }
        AlertDialog.Builder(activity)
            .setTitle(text(activity, R.string.googleone_account_title))
            .setSingleChoiceItems(entries, checked) { dialog, index ->
                GoogleOneAccountHint.select(activity, if (index == 0) null else accounts[index - 1])
                dialog.dismiss()
                Toast.makeText(activity, text(activity, R.string.googleone_account_saved, accountSummary(activity)), Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton(text(activity, R.string.googleone_cancel), null)
            .show()
        if (accounts.isEmpty()) {
            Toast.makeText(activity, text(activity, R.string.googleone_account_list_empty), Toast.LENGTH_LONG).show()
        }
    }

    private fun showPlayCompatibility() {
        startBillingSession(R.string.googleone_querying) { billing, id ->
            val activity = activityRef.get() ?: return@startBillingSession
            val diagnostic = PlayBillingCompatibility.report(activity, billing)
            onActivity(id) { current ->
                AlertDialog.Builder(current)
                    .setTitle(text(current, R.string.googleone_menu_compatibility))
                    .setMessage(diagnostic)
                    .setPositiveButton(text(current, R.string.googleone_ok), null)
                    .show()
            }
        }
    }

    private fun showReadOnlyTools(activity: Activity) {
        val items = arrayOf(
            text(activity, R.string.googleone_readonly_region),
            text(activity, R.string.googleone_readonly_redeem),
            text(activity, R.string.googleone_readonly_pro_offers),
        )
        AlertDialog.Builder(activity)
            .setTitle(text(activity, R.string.googleone_readonly_tools_title))
            .setItems(items) { _, index ->
                when (index) {
                    0 -> AlertDialog.Builder(activity)
                        .setTitle(text(activity, R.string.googleone_readonly_region))
                        .setMessage(PlayEnvironmentInspector.read(activity))
                        .setPositiveButton(text(activity, R.string.googleone_ok), null)
                        .show()

                    1 -> showRedeemLinkDialog(activity)

                    2 -> query(listOf("g1.2tb.ai.subs_variant"))
                }
            }
            .setNegativeButton(text(activity, R.string.googleone_close), null)
            .show()
    }

    private fun showRedeemLinkDialog(activity: Activity) {
        val input = EditText(activity).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            hint = "https://one.google.com/redeem/..."
            setSingleLine(false)
        }
        AlertDialog.Builder(activity)
            .setTitle(text(activity, R.string.googleone_readonly_redeem))
            .setMessage(text(activity, R.string.googleone_readonly_redeem_explain))
            .setView(input)
            .setNegativeButton(text(activity, R.string.googleone_cancel), null)
            .setPositiveButton(text(activity, R.string.googleone_readonly_open_official)) { _, _ ->
                val raw = input.text.toString().trim()
                val uri = runCatching { Uri.parse(raw) }.getOrNull()
                val host = uri?.host?.lowercase().orEmpty()
                val path = uri?.path.orEmpty()
                val valid = uri?.scheme == "https" && (
                    (
                        host == "one.google.com" &&
                            (path.startsWith("/offer/") || path.startsWith("/redeem/"))
                        ) ||
                        (
                            host == "serviceactivation.google.com" &&
                                path.startsWith("/subscription/new/")
                            )
                    )
                if (!valid) {
                    AlertDialog.Builder(activity)
                        .setMessage(text(activity, R.string.googleone_readonly_redeem_invalid))
                        .setPositiveButton(text(activity, R.string.googleone_ok), null)
                        .show()
                    return@setPositiveButton
                }
                runCatching { activity.startActivity(Intent(Intent.ACTION_VIEW, uri)) }
                    .onFailure {
                        Toast.makeText(
                            activity,
                            text(activity, R.string.googleone_readonly_open_failed),
                            Toast.LENGTH_SHORT,
                        ).show()
                    }
            }
            .show()
    }

    private fun openPlayDiagnostics(activity: Activity) {
        try {
            activity.startActivity(
                Intent().setClassName(
                    "io.github.xiaotong6666.maihoku",
                    "io.github.xiaotong6666.maihoku.features.playstore.PlayDiagnosticsActivity",
                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        } catch (error: Exception) {
            Log.w(TAG, "Unable to open Play diagnostics", error)
            notice(R.string.googleone_open_diagnostics_failed)
        }
    }

    override fun openPlaySubscriptions(activity: Activity) {
        try {
            activity.startActivity(
                Intent(
                    Intent.ACTION_VIEW,
                    Uri.parse("https://play.google.com/store/account/subscriptions"),
                ),
            )
        } catch (error: Exception) {
            Log.w(TAG, "Unable to open Play subscription management", error)
            notice(R.string.googleone_play_subscriptions_failed)
        }
    }

    override fun showReport(activity: Activity) = diagnosticsUi.showReport(activity, lastQueryReport)

    private fun query(productIds: List<String>, scanPreset: GoogleOneSkuDiscovery.ScanPreset? = null) {
        offerMenus.beginScan(scanPreset)
        productQuery?.cancel()
        productQuery = null
        lastQueryReport?.cancel()
        activeQueryReportId = null
        val report = GoogleOneQueryReport(productIds)
        lastQueryReport = report
        startBillingSession(
            R.string.googleone_querying,
            onFailed = { code ->
                if (code != null) report.recordBillingEvent("billing_setup_failure", code)
                finishReportWithFailure(report, null)
            },
        ) { billing, id ->
            activeQueryReportId = id
            report.recordBillingEvent("billing_setup", BillingClient.BillingResponseCode.OK)
            onActivity(id) {
                showQueryProgress(it, id, productIds.size)
                queryProducts(billing, id, productIds, report, scanPreset)
            }
        }
    }

    private fun showQueryProgress(activity: Activity, id: Int, count: Int) {
        queryProgressDialog?.dismiss()
        queryProgressDialog = AlertDialog.Builder(activity)
            .setTitle(text(activity, R.string.googleone_query_progress_title))
            .setMessage(text(activity, R.string.googleone_query_progress, 0, count, 0, 0))
            .setNegativeButton(text(activity, R.string.googleone_scan_stop)) { _, _ ->
                cancelQuery(id)
            }
            .setOnCancelListener { cancelQuery(id) }
            .show()
    }

    private fun updateQueryProgress(id: Int, summary: GoogleOneQueryReport.Summary) {
        onActivity(id) { activity ->
            queryProgressDialog?.setMessage(
                text(
                    activity,
                    R.string.googleone_query_progress,
                    summary.queried,
                    summary.requested,
                    summary.returned,
                    summary.offers,
                ),
            )
        }
    }

    private fun cancelQuery(id: Int) {
        if (!isCurrent(id)) return
        productQuery?.cancel()
        productQuery = null
        offerMenus.clear()
        lastQueryReport?.cancel()
        activeQueryReportId = null
        queryProgressDialog = null
        requestId++
        client?.endConnection()
        client = null
        notice(R.string.googleone_query_canceled)
    }

    private fun finishReportWithFailure(report: GoogleOneQueryReport, batch: Int?) {
        report.fail(batch)
        val activity = activityRef.get() ?: return
        activity.runOnUiThread {
            if (lastQueryReport === report) {
                queryProgressDialog?.dismiss()
                queryProgressDialog = null
            }
        }
    }

    override fun beginBillingSession(noticeId: Int, onReady: (BillingClient, Int) -> Unit) = startBillingSession(noticeId, onReady = onReady)

    override fun beginCheckout(): Boolean {
        if (multiCheckoutInFlight) return false
        multiCheckoutInFlight = true
        return true
    }

    override fun endCheckout() {
        multiCheckoutInFlight = false
    }

    private fun startBillingSession(
        noticeId: Int,
        onFailed: ((Int?) -> Unit)? = null,
        onReady: (BillingClient, Int) -> Unit,
    ) {
        if (closed) return
        val activity = activityRef.get() ?: return
        if (GoogleOneAccountHint.selectedAccount != null) {
            val accounts = GoogleOneAccountHint.googleAccounts(activity)
            if (accounts == null) {
                notice(R.string.googleone_account_list_failed)
                onFailed?.invoke(null)
                return
            }
            if (clearUnavailableAccount(activity, accounts)) {
                onFailed?.invoke(null)
                return
            }
        }
        productQuery?.cancel()
        productQuery = null
        if (activeQueryReportId != null) lastQueryReport?.cancel()
        requestId += 1
        val currentRequest = requestId
        purchaseFlow = GoogleOnePurchaseFlow()
        checkoutStartedAt = 0L
        lastResumeReconciliation = 0L
        BillingDiagnostics.event("GoogleOne", "billing_begin", "request=" + currentRequest + " action=" + noticeId)
        val startedAt = SystemClock.elapsedRealtime()
        activeQueryReportId = null
        multiCheckoutInFlight = false
        queryProgressDialog?.dismiss()
        queryProgressDialog = null
        client?.endConnection()
        client = null
        notice(noticeId)
        try {
            val billing = BillingClient.newBuilder(activity.applicationContext)
                .setListener(
                    PurchasesUpdatedListener { result, purchases ->
                        val code = result.responseCode
                        val returned = purchases.orEmpty().toList()
                        onActivity(currentRequest) {
                            BillingDiagnostics.event(
                                "GoogleOne",
                                "purchase_callback",
                                "request=" + currentRequest + " code=" + code +
                                    " purchases=" + returned.size,
                            )
                            multiCheckoutInFlight = false
                            val observed = returned.filter { it.packageName == GOOGLE_ONE_PACKAGE }
                            val state = purchaseFlow.callback(code, observed.map(::observedPurchase))
                            purchaseTrace.record(
                                "purchase_callback",
                                code,
                                observed.flatMap { it.products },
                                observed.size,
                                request = currentRequest,
                                state = state.name,
                                elapsedMs = checkoutElapsedMs(),
                            )
                            recordBillingEventForQuery(currentRequest, "purchase_callback", code)
                            notice(R.string.googleone_purchase_callback, code)
                            if (code == BillingClient.BillingResponseCode.OK) {
                                uiHandler.postDelayed({ client?.let { verifyPurchaseAfterCallback(it, currentRequest) } }, 5_000L)
                                uiHandler.postDelayed({ client?.let { verifyPurchaseAfterCallback(it, currentRequest) } }, 30_000L)
                            }
                        }
                    },
                )
                .enablePendingPurchases(PendingPurchasesParams.newBuilder().enableOneTimeProducts().build())
                .enableAutoServiceReconnection()
                .build()
            client = billing
            billing.startConnection(
                object : BillingClientStateListener {
                    override fun onBillingSetupFinished(result: BillingResult) {
                        val code = result.responseCode
                        val message = result.debugMessage
                        onActivity(currentRequest) {
                            BillingDiagnostics.event(
                                "GoogleOne",
                                "billing_ready",
                                "request=" + currentRequest + " code=" + code +
                                    " durationMs=" + (SystemClock.elapsedRealtime() - startedAt),
                            )
                            if (code == BillingClient.BillingResponseCode.OK) {
                                onReady(billing, currentRequest)
                            } else {
                                onFailed?.invoke(code)
                                failure(currentRequest, R.string.googleone_connection_failed, code, message)
                            }
                        }
                    }

                    override fun onBillingServiceDisconnected() {
                        onActivity(currentRequest) {
                            BillingDiagnostics.event("GoogleOne", "billing_disconnected", "request=" + currentRequest)
                            purchaseTrace.record(
                                "billing_disconnected",
                                BillingClient.BillingResponseCode.SERVICE_DISCONNECTED,
                                request = currentRequest,
                                state = purchaseFlow.disconnected().name,
                                elapsedMs = checkoutElapsedMs(),
                            )
                            onFailed?.invoke(BillingClient.BillingResponseCode.SERVICE_DISCONNECTED)
                            failure(currentRequest, R.string.googleone_connection_lost)
                        }
                    }
                },
            )
        } catch (error: Throwable) {
            BillingDiagnostics.failure("GoogleOne", "billing_init", error)
            onFailed?.invoke(null)
            Log.e(TAG, "Billing client initialization failed", error)
            failure(currentRequest, R.string.googleone_init_failed, error.javaClass.simpleName)
        }
    }

    private fun recordBillingEventForQuery(id: Int, stage: String, code: Int) {
        if (isCurrent(id) && activeQueryReportId == id) {
            lastQueryReport?.recordBillingEvent(stage, code)
        }
    }

    private fun queryProducts(
        billing: BillingClient,
        id: Int,
        productIds: List<String>,
        report: GoogleOneQueryReport,
        scanPreset: GoogleOneSkuDiscovery.ScanPreset?,
    ) {
        productQuery?.cancel()
        productQuery = GoogleOneProductQueryRunner(
            billing = billing,
            requestId = id,
            productIds = productIds,
            report = report,
            handler = uiHandler,
            isCurrent = { isCurrent(id) },
            toReportOffers = { product ->
                product.subscriptionOfferDetails.orEmpty().map { offer -> offerFrom(product, offer).toReportOffer() }
            },
            onBatchCommitted = { actual, offers ->
                runCatching { foundSkuCache.record(actual.map { it.productId }, offers) }
                    .onFailure { Log.w(TAG, "Unable to save found SKUs", it) }
                updateQueryProgress(id, report.summaryCounts())
            },
            onFailure = { index, code, message, timedOut ->
                finishReportWithFailure(report, index + 1)
                if (timedOut) {
                    failure(id, R.string.googleone_query_timeout, index + 1, productIds.chunked(GoogleOneSkuParser.BATCH_SIZE).size)
                } else {
                    failure(
                        id,
                        R.string.googleone_query_batch_failed,
                        index + 1,
                        productIds.chunked(GoogleOneSkuParser.BATCH_SIZE).size,
                        code,
                        message,
                    )
                }
            },
            onComplete = { products ->
                val discovered = products.flatMap { product ->
                    product.subscriptionOfferDetails.orEmpty().map { offer -> offerFrom(product, offer) }
                }
                // Keep Play's original offer order for archive first-offer selection.
                offerMenus.rememberRawOffers(id, discovered)
                val offers = discovered.sortedWith(
                    compareByDescending<GoogleOneOffer> { it.isFreeTrial }
                        .thenByDescending { OfferPricing.freeDurationDays(it.phases) },
                )
                report.complete()
                val difference = skuDiffHistory.record(report)
                BillingDiagnostics.event(
                    "GoogleOne",
                    "sku_diff",
                    "observed=" + products.size + " changed=" + (difference?.modified?.size ?: -1),
                )
                BillingDiagnostics.event(
                    "GoogleOne",
                    "query_complete",
                    "skus=" + productIds.size + " returned=" + products.size + " offers=" + offers.size,
                )
                onActivity(id) {
                    queryProgressDialog?.dismiss()
                    queryProgressDialog = null
                    if (scanPreset != null) {
                        BillingDiagnostics.event(
                            "GoogleOne",
                            "candidate_scan",
                            "preset=" + scanPreset.name + " visibleOffers=" + offers.size +
                                " allOffers=" + discovered.size,
                        )
                    }
                    offerMenus.showOfferFilters(it, id, offers, productIds.size)
                }
            },
        ).also { it.start() }
    }

    private fun verifyPurchaseAfterCallback(billing: BillingClient, id: Int) {
        if (!isCurrent(id)) return
        val params = QueryPurchasesParams.newBuilder().setProductType(BillingClient.ProductType.SUBS).build()
        val before = purchaseFlow.beginReconciliation()
        purchaseTrace.record("reconcile_start", request = id, state = before.name, elapsedMs = checkoutElapsedMs())
        try {
            billing.queryPurchasesAsync(params) { result, purchases ->
                val code = result.responseCode
                val returned = purchases.orEmpty().toList()
                onActivity(id) {
                    val current = returned.filter { it.packageName == GOOGLE_ONE_PACKAGE }
                    val state = purchaseFlow.reconciled(code, current.map(::observedPurchase))
                    BillingDiagnostics.event(
                        "GoogleOne",
                        "post_purchase_query",
                        "code=" + code + " appPurchases=" + current.size,
                    )
                    if (code == BillingClient.BillingResponseCode.OK) {
                        val difference = subscriptions.recordOrders(current)
                        if (difference?.hasChanges == true) {
                            purchaseTrace.record(
                                "post_purchase_order_changed",
                                count = difference.added + difference.missing + difference.changed,
                            )
                        }
                    }
                    purchaseTrace.record(
                        "post_purchase_query",
                        code,
                        if (code == BillingClient.BillingResponseCode.OK) current.flatMap { it.products } else emptyList(),
                        if (code == BillingClient.BillingResponseCode.OK) current.size else null,
                        request = id,
                        state = state.name,
                        elapsedMs = checkoutElapsedMs(),
                    )
                }
            }
        } catch (error: Exception) {
            Log.w(TAG, "Post-purchase status query failed", error)
            purchaseTrace.record(
                "post_purchase_exception",
                request = id,
                state = purchaseFlow.state.name,
                elapsedMs = checkoutElapsedMs(),
            )
        }
    }

    override fun fetchPurchases(
        billing: BillingClient,
        id: Int,
        onSuccess: (List<Purchase>) -> Unit,
    ) {
        try {
            val params = QueryPurchasesParams.newBuilder()
                .setProductType(BillingClient.ProductType.SUBS)
                .build()
            billing.queryPurchasesAsync(params) { result, purchases ->
                val code = result.responseCode
                val message = result.debugMessage
                val returned = purchases.orEmpty().toList()
                BillingDiagnostics.event(
                    "GoogleOne",
                    "query_purchases_callback",
                    "request=" + id + " onMain=" + (Looper.myLooper() == Looper.getMainLooper()),
                )
                onActivity(id) {
                    BillingDiagnostics.event(
                        "GoogleOne",
                        "query_purchases",
                        "request=" + id + " code=" + code +
                            " returned=" + returned.size +
                            " googleOne=" + returned.count { it.packageName == GOOGLE_ONE_PACKAGE },
                    )
                    if (code != BillingClient.BillingResponseCode.OK) {
                        failure(id, R.string.googleone_subscription_query_failed, code, message)
                    } else {
                        onSuccess(returned)
                    }
                }
            }
        } catch (error: Throwable) {
            Log.e(TAG, "Subscription query failed", error)
            failure(id, R.string.googleone_subscription_query_exception, error.javaClass.simpleName)
        }
    }

    override fun launchOfficialBilling(
        activity: Activity,
        id: Int,
        offer: GoogleOneOffer,
        oldPurchase: Purchase?,
        replacementMode: Int,
        requireTimeExtensionCandidate: Boolean,
        onLaunchResult: ((Int) -> Unit)?,
    ) {
        if (!isCurrent(id) || activity.isFinishing || activity.isDestroyed) return
        val billing = client ?: return
        notice(R.string.googleone_refreshing_offer)
        try {
            val params = QueryProductDetailsParams.newBuilder()
                .setProductList(
                    listOf(
                        QueryProductDetailsParams.Product.newBuilder()
                            .setProductId(offer.product.productId)
                            .setProductType(BillingClient.ProductType.SUBS)
                            .build(),
                    ),
                )
                .build()
            billing.queryProductDetailsAsync(
                params,
                ProductDetailsResponseListener { result, details ->
                    if (!isCurrent(id)) return@ProductDetailsResponseListener
                    if (result.responseCode != BillingClient.BillingResponseCode.OK) {
                        failure(id, R.string.googleone_offer_refresh_failed, result.responseCode, result.debugMessage)
                        return@ProductDetailsResponseListener
                    }
                    val product = details.productDetailsList.firstOrNull { it.productId == offer.product.productId }
                    val matched = product?.subscriptionOfferDetails.orEmpty().firstOrNull {
                        it.basePlanId == offer.details.basePlanId && it.offerId == offer.details.offerId
                    }
                    if (product == null || matched == null) {
                        failure(id, R.string.googleone_offer_unavailable)
                        return@ProductDetailsResponseListener
                    }
                    val refreshed = offerFrom(product, matched)
                    onActivity(id) { currentActivity ->
                        if (offer.hasSameTerms(refreshed)) {
                            launchWithCurrentOffer(
                                currentActivity,
                                id,
                                refreshed,
                                oldPurchase,
                                replacementMode,
                                requireTimeExtensionCandidate,
                                onLaunchResult,
                            )
                        } else {
                            // Reconfirm changed terms before checkout.
                            AlertDialog.Builder(currentActivity)
                                .setTitle(text(currentActivity, R.string.googleone_offer_changed_title))
                                .setMessage(
                                    text(
                                        currentActivity,
                                        R.string.googleone_offer_changed_message,
                                        offer.product.productId,
                                        describePhases(currentActivity, offer.phases),
                                        describePhases(currentActivity, refreshed.phases),
                                    ),
                                )
                                .setNegativeButton(text(currentActivity, R.string.googleone_cancel), null)
                                .setPositiveButton(text(currentActivity, R.string.googleone_open_checkout)) { _, _ ->
                                    launchOfficialBilling(
                                        currentActivity,
                                        id,
                                        refreshed,
                                        oldPurchase,
                                        replacementMode,
                                        requireTimeExtensionCandidate,
                                        onLaunchResult,
                                    )
                                }
                                .show()
                        }
                    }
                },
            )
        } catch (error: Throwable) {
            Log.e(TAG, "Offer refresh failed", error)
            failure(id, R.string.googleone_checkout_exception, error.javaClass.simpleName)
        }
    }

    private fun launchWithCurrentOffer(
        activity: Activity,
        id: Int,
        offer: GoogleOneOffer,
        oldPurchase: Purchase?,
        replacementMode: Int,
        requireTimeExtensionCandidate: Boolean,
        onLaunchResult: ((Int) -> Unit)?,
    ) {
        if (!isCurrent(id) || activity.isFinishing || activity.isDestroyed) return
        if (oldPurchase == null) {
            if (requireTimeExtensionCandidate) {
                failure(id, R.string.googleone_subscription_changed)
                return
            }
            launchWithCurrentTerms(activity, id, offer, null, replacementMode, false, onLaunchResult)
            return
        }
        // Recheck the old purchase after refreshing pricing.
        val billing = client ?: return
        fetchPurchases(billing, id) { purchases ->
            val current = purchases.firstOrNull {
                GoogleOneReplacementPolicy.isSameActiveSubscription(oldPurchase, it) &&
                    (
                        !requireTimeExtensionCandidate ||
                            GoogleOneReplacementPolicy.isTimeExtensionCandidate(it, offer.product.productId)
                        )
            }
            if (current == null) {
                failure(id, R.string.googleone_subscription_changed)
                return@fetchPurchases
            }
            onActivity(id) {
                launchWithCurrentTerms(
                    it,
                    id,
                    offer,
                    current,
                    replacementMode,
                    requireTimeExtensionCandidate,
                    onLaunchResult,
                )
            }
        }
    }

    private fun launchWithCurrentTerms(
        activity: Activity,
        id: Int,
        offer: GoogleOneOffer,
        oldPurchase: Purchase?,
        replacementMode: Int,
        requireTimeExtensionCandidate: Boolean,
        onLaunchResult: ((Int) -> Unit)?,
    ) {
        if (!isCurrent(id) || activity.isFinishing || activity.isDestroyed) return
        val billing = client ?: return
        if (requireTimeExtensionCandidate &&
            (
                oldPurchase == null ||
                    replacementMode != BillingFlowParams.SubscriptionUpdateParams.ReplacementMode.CHARGE_FULL_PRICE ||
                    !GoogleOneReplacementPolicy.isTimeExtensionCandidate(oldPurchase, offer.product.productId)
                )
        ) {
            failure(id, R.string.googleone_subscription_changed)
            return
        }
        try {
            val entry = BillingFlowParams.ProductDetailsParams.newBuilder()
                .setProductDetails(offer.product)
                .setOfferToken(offer.details.offerToken)
                .build()
            val builder = BillingFlowParams.newBuilder()
                .setProductDetailsParamsList(listOf(entry))
            if (oldPurchase != null) {
                if (!GoogleOneReplacementPolicy.isReplaceable(oldPurchase)) {
                    failure(id, R.string.googleone_no_replaceable_subscription)
                    return
                }
                builder.setSubscriptionUpdateParams(
                    BillingFlowParams.SubscriptionUpdateParams.newBuilder()
                        .setOldPurchaseToken(oldPurchase.purchaseToken)
                        .setSubscriptionReplacementMode(replacementMode)
                        .build(),
                )
            }
            val params = builder.build()
            val result = billing.launchBillingFlow(activity, params)
            onLaunchResult?.invoke(result.responseCode)
            recordCheckoutLaunch(
                id,
                if (oldPurchase != null) "replacement_checkout_launch" else "checkout_launch",
                result.responseCode,
                listOf(offer.product.productId),
            )
            recordBillingEventForQuery(
                id,
                if (oldPurchase != null) "replacement_checkout_launch" else "checkout_launch",
                result.responseCode,
            )
            if (result.responseCode != BillingClient.BillingResponseCode.OK) {
                failure(id, R.string.googleone_checkout_failed, result.responseCode, result.debugMessage)
            } else {
                Log.i(TAG, "Official Play checkout launched; replacement=" + (oldPurchase != null) + "; user must confirm manually")
            }
        } catch (error: Throwable) {
            onLaunchResult?.invoke(BillingClient.BillingResponseCode.ERROR)
            recordBillingEventForQuery(id, "checkout_exception", BillingClient.BillingResponseCode.ERROR)
            Log.e(TAG, "Official checkout launch failed", error)
            failure(id, R.string.googleone_checkout_exception, error.javaClass.simpleName)
        }
    }

    override fun recordCheckoutLaunch(id: Int, stage: String, code: Int, products: Collection<String>) {
        checkoutStartedAt = SystemClock.elapsedRealtime()
        val state = purchaseFlow.launched(products, code)
        purchaseTrace.record(stage, code, products.toList(), request = id, state = state.name, elapsedMs = 0L)
    }

    private fun observedPurchase(purchase: Purchase) = GoogleOnePurchaseFlow.ObservedPurchase(
        purchase.products.toSet(),
        purchase.purchaseState,
    )

    private fun checkoutElapsedMs(): Long? = checkoutStartedAt.takeIf { it > 0L }
        ?.let { SystemClock.elapsedRealtime() - it }

    override fun isCurrent(id: Int): Boolean = !closed && id == requestId

    override fun onActivity(id: Int, action: (Activity) -> Unit) {
        val activity = activityRef.get() ?: return
        activity.runOnUiThread {
            if (isCurrent(id) && !activity.isFinishing && !activity.isDestroyed) {
                try {
                    action(activity)
                } catch (error: Throwable) {
                    Log.e(TAG, "Google One UI operation failed", error)
                }
            }
        }
    }

    private fun text(activity: Activity, resourceId: Int, vararg arguments: Any): String = ModuleResources.text(activity, resourceId, *arguments)

    override fun describePhases(activity: Activity, phases: List<OfferPhase>): String {
        if (phases.isEmpty()) return text(activity, R.string.googleone_pricing_unavailable)
        return phases.mapIndexed { index, phase ->
            val price = if (phase.amountMicros == 0L) {
                text(activity, R.string.googleone_free_price)
            } else {
                phase.formattedPrice
            }
            val cycleText = if (phase.billingCycles > 0) {
                text(activity, R.string.googleone_phase_cycles, phase.billingCycles)
            } else {
                text(activity, R.string.googleone_phase_ongoing)
            }
            text(activity, R.string.googleone_phase_line, index + 1, price, phase.billingPeriod, cycleText)
        }.joinToString("\n") + "\n\n" +
            (
                OfferPricing.finiteCharges(phases)?.let { charge ->
                    text(activity, R.string.googleone_finite_phase_sum, charge.amount, charge.currency)
                } ?: text(activity, R.string.googleone_finite_phase_unknown)
                ) +
            "\n" + text(activity, R.string.googleone_checkout_charge_notice)
    }

    override fun failure(id: Int, resourceId: Int, vararg arguments: Any) {
        onActivity(id) { activity ->
            val message = text(activity, resourceId, *arguments)
            Log.w(TAG, message)
            Toast.makeText(activity, message, Toast.LENGTH_LONG).show()
        }
    }

    override fun notice(resourceId: Int, vararg arguments: Any) {
        val activity = activityRef.get() ?: return
        activity.runOnUiThread {
            if (!closed && !activity.isFinishing && !activity.isDestroyed) {
                Toast.makeText(activity, text(activity, resourceId, *arguments), Toast.LENGTH_SHORT).show()
            }
        }
    }

    fun onHostResumed() {
        upgradeProbeController.onResume()
        val resumedBilling = client
        if (resumedBilling != null) {
            manualTrials.onHostResumed(resumedBilling, requestId)
            planA.onHostResumed(resumedBilling, requestId)
        }
        if (purchaseFlow.state == GoogleOnePurchaseFlow.State.IDLE ||
            purchaseFlow.state == GoogleOnePurchaseFlow.State.CANCELED
        ) {
            return
        }
        val billing = client ?: return
        val now = SystemClock.elapsedRealtime()
        if (now - lastResumeReconciliation < 2_000L) return
        lastResumeReconciliation = now
        verifyPurchaseAfterCallback(billing, requestId)
    }
    fun onHostPaused() = upgradeProbeController.onPause()

    fun close() {
        upgradeProbeController.stop()
        productQuery?.cancel()
        productQuery = null
        offerMenus.clear()
        closed = true
        requestId++
        activeQueryReportId = null
        lastQueryReport?.cancel()
        queryProgressDialog?.dismiss()
        queryProgressDialog = null
        client?.endConnection()
        client = null
        activityRef.clear()
    }

    private companion object {
        const val TAG = "GoogleOneBilling"
        const val GOOGLE_ONE_PACKAGE = "com.google.android.apps.subscriptions.red"
    }
}
