package io.github.xiaotong6666.maihoku.features.googleone

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import com.android.billingclient.api.BillingClient
import com.android.billingclient.api.BillingFlowParams
import com.android.billingclient.api.ProductDetails
import com.android.billingclient.api.Purchase
import io.github.xiaotong6666.maihoku.R
import io.github.xiaotong6666.maihoku.features.billing.BillingDiagnostics
import io.github.xiaotong6666.maihoku.features.googleone.billing.GoogleOneOffer
import io.github.xiaotong6666.maihoku.features.googleone.billing.GoogleOneReplacementPolicy
import io.github.xiaotong6666.maihoku.features.googleone.billing.GoogleOneSubscriptionSnapshot
import io.github.xiaotong6666.maihoku.features.googleone.billing.GoogleOneSubscriptionSourceAssessment
import io.github.xiaotong6666.maihoku.features.googleone.billing.OfferPhase
import io.github.xiaotong6666.maihoku.features.googleone.query.GoogleOneOrderDiff
import io.github.xiaotong6666.maihoku.features.googleone.query.GoogleOneOrderHistory
import io.github.xiaotong6666.maihoku.features.googleone.query.GoogleOneProductDetailsQuery
import io.github.xiaotong6666.maihoku.features.googleone.query.GoogleOnePurchaseTrace
import io.github.xiaotong6666.maihoku.features.playstore.GoogleOneEvidenceClient
import io.github.xiaotong6666.maihoku.hook.ModuleResources
import java.text.DateFormat
import java.util.Date
import java.util.Locale
import io.github.xiaotong6666.maihoku.MaiHokuLog as Log

/** Current subscription observation and replacement selection; checkout is host-owned. */
internal class GoogleOneSubscriptionController(
    private val host: GoogleOneSessionAccess,
    context: Context,
    private val purchaseTrace: GoogleOnePurchaseTrace,
) {
    private val orderHistory = GoogleOneOrderHistory(context)
    private var lastSubscriptionSnapshot: GoogleOneSubscriptionSnapshot? = null
    private val client get() = host.billing

    fun recordOrders(purchases: List<Purchase>) = orderHistory.record(purchases)
    private fun isCurrent(id: Int) = host.isCurrent(id)
    private fun notice(id: Int, vararg args: Any) = host.notice(id, *args)
    private fun failure(id: Int, resourceId: Int, vararg args: Any) = host.failure(id, resourceId, *args)
    private fun fetchPurchases(billing: BillingClient, id: Int, callback: (List<Purchase>) -> Unit) = host.fetchPurchases(billing, id, callback)
    private fun onActivity(id: Int, block: (Activity) -> Unit) = host.onActivity(id, block)
    private fun openPlaySubscriptions(activity: Activity) = host.openPlaySubscriptions(activity)
    private fun describePhases(activity: Activity, phases: List<OfferPhase>) = host.describePhases(activity, phases)
    private fun text(activity: Activity, id: Int, vararg args: Any) = ModuleResources.text(activity, id, *args)
    private fun recordCheckoutLaunch(id: Int, stage: String, code: Int, products: Collection<String>) = host.recordCheckoutLaunch(id, stage, code, products)
    private fun startBillingSession(noticeId: Int, ready: (BillingClient, Int) -> Unit) = host.beginBillingSession(noticeId, ready)
    private fun offerFrom(product: ProductDetails, offer: ProductDetails.SubscriptionOfferDetails) = GoogleOneOffer.from(product, offer)
    private fun launchOfficialBilling(
        activity: Activity,
        id: Int,
        offer: GoogleOneOffer,
        oldPurchase: Purchase? = null,
        replacementMode: Int = BillingFlowParams.SubscriptionUpdateParams.ReplacementMode.CHARGE_FULL_PRICE,
        requireTimeExtensionCandidate: Boolean = false,
    ) = host.launchOfficialBilling(activity, id, offer, oldPurchase, replacementMode, requireTimeExtensionCandidate)

    fun showSubscriptionActions(activity: Activity, id: Int, offer: GoogleOneOffer) {
        val actions = arrayOf(
            text(activity, R.string.googleone_resubscribe),
            text(activity, R.string.googleone_replace_subscription),
            text(activity, R.string.googleone_try_extend_subscription),
            text(activity, R.string.googleone_item_level_replace),
        )
        AlertDialog.Builder(activity)
            .setTitle(text(activity, R.string.googleone_subscription_actions))
            .setItems(actions) { _, index ->
                when (index) {
                    0 -> queryResubscription(id, offer)
                    1 -> queryReplaceableSubscriptions(id, offer)
                    2 -> queryTimeExtensionCandidates(id, offer)
                    3 -> queryItemLevelReplacement(id, offer)
                }
            }
            .setNegativeButton(text(activity, R.string.googleone_cancel), null)
            .show()
    }

    /** Same-SKU resubscription omits SubscriptionUpdateParams. */
    private fun queryResubscription(id: Int, offer: GoogleOneOffer) {
        if (!isCurrent(id)) return
        val billing = client ?: return
        notice(R.string.googleone_querying_subscriptions)
        fetchPurchases(billing, id) { purchases ->
            captureSubscriptionBaseline(purchases)
            val matching = purchases.filter {
                GoogleOneReplacementPolicy.isCanceledMatchingProduct(it, offer.product.productId)
            }
            onActivity(id) { activity ->
                if (matching.isEmpty()) {
                    AlertDialog.Builder(activity)
                        .setTitle(text(activity, R.string.googleone_resubscribe))
                        .setMessage(
                            text(activity, R.string.googleone_resubscribe_unavailable, offer.product.productId),
                        )
                        .setNegativeButton(text(activity, R.string.googleone_cancel), null)
                        .setPositiveButton(text(activity, R.string.googleone_menu_play_subscriptions)) { _, _ ->
                            openPlaySubscriptions(activity)
                        }
                        .show()
                    return@onActivity
                }
                AlertDialog.Builder(activity)
                    .setTitle(text(activity, R.string.googleone_resubscribe))
                    .setItems(matching.map { it.products.joinToString(", ") }.toTypedArray()) { _, index ->
                        val old = matching[index]
                        AlertDialog.Builder(activity)
                            .setTitle(text(activity, R.string.googleone_resubscribe_confirm_title))
                            .setMessage(
                                text(
                                    activity,
                                    R.string.googleone_resubscribe_confirm,
                                    offer.product.productId,
                                    describePhases(activity, offer.phases),
                                ),
                            )
                            .setNegativeButton(text(activity, R.string.googleone_cancel), null)
                            .setPositiveButton(text(activity, R.string.googleone_open_checkout)) { _, _ ->
                                recheckAndLaunchResubscription(id, offer, old)
                            }
                            .show()
                    }
                    .setNegativeButton(text(activity, R.string.googleone_cancel), null)
                    .show()
            }
        }
    }

    private fun recheckAndLaunchResubscription(
        id: Int,
        offer: GoogleOneOffer,
        previous: Purchase,
    ) {
        if (!isCurrent(id)) return
        val billing = client ?: return
        notice(R.string.googleone_rechecking_subscription)
        fetchPurchases(billing, id) { purchases ->
            val fresh = purchases.firstOrNull {
                GoogleOneReplacementPolicy.isSameActiveSubscription(previous, it) &&
                    GoogleOneReplacementPolicy.isCanceledMatchingProduct(it, offer.product.productId)
            }
            if (fresh == null) {
                failure(id, R.string.googleone_subscription_changed)
                return@fetchPurchases
            }
            onActivity(id) { launchOfficialBilling(it, id, offer) }
        }
    }

    private fun queryReplaceableSubscriptions(id: Int, offer: GoogleOneOffer) {
        if (!isCurrent(id)) return
        val billing = client ?: return
        notice(R.string.googleone_querying_subscriptions)
        fetchPurchases(billing, id) { purchases ->
            captureSubscriptionBaseline(purchases)
            val candidates = purchases.filter(GoogleOneReplacementPolicy::isReplaceable)
            onActivity(id) { activity -> showReplacementCandidates(activity, id, offer, candidates) }
        }
    }

    /** Same-SKU replacement with CHARGE_FULL_PRICE; Play alone determines the resulting entitlement. */
    private fun queryTimeExtensionCandidates(id: Int, offer: GoogleOneOffer) {
        if (!isCurrent(id)) return
        val billing = client ?: return
        notice(R.string.googleone_querying_subscriptions)
        fetchPurchases(billing, id) { purchases ->
            captureSubscriptionBaseline(purchases)
            val candidates = purchases.filter {
                GoogleOneReplacementPolicy.isTimeExtensionCandidate(it, offer.product.productId)
            }
            onActivity(id) { activity -> showTimeExtensionCandidates(activity, id, offer, candidates) }
        }
    }

    private fun showTimeExtensionCandidates(
        activity: Activity,
        id: Int,
        offer: GoogleOneOffer,
        candidates: List<Purchase>,
    ) {
        if (candidates.isEmpty()) {
            AlertDialog.Builder(activity)
                .setTitle(text(activity, R.string.googleone_try_extend_subscription))
                .setMessage(text(activity, R.string.googleone_time_extension_unavailable, offer.product.productId))
                .setNegativeButton(text(activity, R.string.googleone_cancel), null)
                .setPositiveButton(text(activity, R.string.googleone_menu_play_subscriptions)) { _, _ ->
                    openPlaySubscriptions(activity)
                }
                .show()
            return
        }
        AlertDialog.Builder(activity)
            .setTitle(text(activity, R.string.googleone_time_extension_choose))
            .setItems(candidates.map { it.products.joinToString(", ") }.toTypedArray()) { _, index ->
                val oldPurchase = candidates[index]
                AlertDialog.Builder(activity)
                    .setTitle(text(activity, R.string.googleone_time_extension_confirm_title))
                    .setMessage(
                        text(
                            activity,
                            R.string.googleone_time_extension_confirm,
                            oldPurchase.products.joinToString(", "),
                            offer.product.productId,
                            offer.details.offerId ?: offer.details.basePlanId,
                            describePhases(activity, offer.phases),
                        ),
                    )
                    .setNegativeButton(text(activity, R.string.googleone_cancel), null)
                    .setPositiveButton(text(activity, R.string.googleone_open_checkout)) { _, _ ->
                        recheckAndLaunchReplacement(
                            id,
                            offer,
                            oldPurchase,
                            BillingFlowParams.SubscriptionUpdateParams.ReplacementMode.CHARGE_FULL_PRICE,
                            requireTimeExtensionCandidate = true,
                        )
                    }
                    .show()
            }
            .setNegativeButton(text(activity, R.string.googleone_cancel), null)
            .show()
    }

    private fun queryItemLevelReplacement(id: Int, offer: GoogleOneOffer) {
        if (!isCurrent(id)) return
        val billing = client ?: return
        notice(R.string.googleone_querying_subscriptions)
        fetchPurchases(billing, id) { purchases ->
            val candidates = purchases.filter {
                GoogleOneReplacementPolicy.isReplaceable(it) && it.products.size == 1
            }
            onActivity(id) { activity ->
                if (candidates.isEmpty()) {
                    AlertDialog.Builder(activity)
                        .setTitle(text(activity, R.string.googleone_item_level_replace))
                        .setMessage(text(activity, R.string.googleone_item_level_unavailable))
                        .setPositiveButton(text(activity, R.string.googleone_ok), null)
                        .show()
                    return@onActivity
                }
                AlertDialog.Builder(activity)
                    .setTitle(text(activity, R.string.googleone_item_level_choose))
                    .setItems(candidates.map { it.products.single() }.toTypedArray()) { _, index ->
                        showItemLevelModes(activity, id, offer, candidates[index])
                    }
                    .setNegativeButton(text(activity, R.string.googleone_cancel), null)
                    .show()
            }
        }
    }

    private fun showItemLevelModes(activity: Activity, id: Int, offer: GoogleOneOffer, previous: Purchase) {
        val oldSku = previous.products.single()
        val options = ITEM_REPLACEMENT_MODES.filter { option ->
            oldSku != offer.product.productId ||
                option.mode == BillingFlowParams.ProductDetailsParams.SubscriptionProductReplacementParams.ReplacementMode.CHARGE_FULL_PRICE ||
                option.mode == BillingFlowParams.ProductDetailsParams.SubscriptionProductReplacementParams.ReplacementMode.WITHOUT_PRORATION
        }
        val labels = options.map { text(activity, R.string.googleone_item_mode_label, text(activity, it.titleId), it.mode) }
        AlertDialog.Builder(activity)
            .setTitle(text(activity, R.string.googleone_item_level_replace))
            .setItems(labels.toTypedArray()) { _, index ->
                AlertDialog.Builder(activity)
                    .setTitle(text(activity, R.string.googleone_item_level_replace))
                    .setMessage(
                        text(
                            activity,
                            R.string.googleone_item_level_confirm,
                            oldSku,
                            offer.product.productId,
                            labels[index],
                            describePhases(activity, offer.phases),
                        ),
                    )
                    .setNegativeButton(text(activity, R.string.googleone_cancel), null)
                    .setPositiveButton(text(activity, R.string.googleone_open_checkout)) { _, _ ->
                        recheckItemLevelReplacement(id, offer, previous, options[index].mode)
                    }
                    .show()
            }
            .setNegativeButton(text(activity, R.string.googleone_cancel), null)
            .show()
    }

    private fun recheckItemLevelReplacement(id: Int, offer: GoogleOneOffer, previous: Purchase, mode: Int) {
        if (!isCurrent(id)) return
        val billing = client ?: return
        fetchPurchases(billing, id) { purchases ->
            val fresh = purchases.firstOrNull {
                GoogleOneReplacementPolicy.isSameActiveSubscription(previous, it) && it.products.size == 1
            }
            if (fresh == null) {
                failure(id, R.string.googleone_subscription_changed)
                return@fetchPurchases
            }
            GoogleOneProductDetailsQuery.fetch(billing, listOf(offer.product.productId), { isCurrent(id) }) { result ->
                when (result) {
                    is GoogleOneProductDetailsQuery.Result.Failed ->
                        failure(id, R.string.googleone_offer_refresh_failed, result.code, result.message)

                    is GoogleOneProductDetailsQuery.Result.Threw -> {
                        Log.e(TAG, "Item-level query failed", result.error)
                        failure(id, R.string.googleone_checkout_exception, result.error.javaClass.simpleName)
                    }

                    is GoogleOneProductDetailsQuery.Result.Success -> {
                        val product = result.products[offer.product.productId]
                        val entry = product?.subscriptionOfferDetails?.firstOrNull {
                            it.basePlanId == offer.details.basePlanId && it.offerId == offer.details.offerId
                        }
                        if (product == null || entry == null || !offer.hasSameTerms(offerFrom(product, entry))) {
                            failure(id, R.string.googleone_multi_cart_refresh)
                        } else {
                            launchItemLevelReplacement(id, billing, fresh, product, entry, mode)
                        }
                    }
                }
            }
        }
    }

    private fun launchItemLevelReplacement(
        id: Int,
        billing: BillingClient,
        purchase: Purchase,
        product: ProductDetails,
        offer: ProductDetails.SubscriptionOfferDetails,
        mode: Int,
    ) {
        onActivity(id) { activity ->
            try {
                val replacement = BillingFlowParams.ProductDetailsParams.SubscriptionProductReplacementParams
                    .newBuilder().setOldProductId(purchase.products.single()).setReplacementMode(mode).build()
                val productParams = BillingFlowParams.ProductDetailsParams.newBuilder()
                    .setProductDetails(product).setOfferToken(offer.offerToken)
                    .setSubscriptionProductReplacementParams(replacement).build()
                val update = BillingFlowParams.SubscriptionUpdateParams.newBuilder()
                    .setOldPurchaseToken(purchase.purchaseToken).build()
                val flow = BillingFlowParams.newBuilder()
                    .setProductDetailsParamsList(listOf(productParams)).setSubscriptionUpdateParams(update).build()
                val outcome = billing.launchBillingFlow(activity, flow)
                recordCheckoutLaunch(id, "item_replacement_launch", outcome.responseCode, listOf(product.productId))
                if (outcome.responseCode != BillingClient.BillingResponseCode.OK) {
                    failure(id, R.string.googleone_checkout_failed, outcome.responseCode, outcome.debugMessage)
                }
            } catch (error: Exception) {
                Log.e(TAG, "Item-level replacement failed", error)
                failure(id, R.string.googleone_checkout_exception, error.javaClass.simpleName)
            }
        }
    }

    fun showSubscriptionStatus() {
        BillingDiagnostics.event("GoogleOne", "subscriptions_requested")
        startBillingSession(R.string.googleone_querying_subscriptions) { billing, id ->
            fetchPurchases(billing, id) { purchases ->
                val googleOnePurchases = purchases.filter {
                    it.packageName == GOOGLE_ONE_PACKAGE
                }
                val current = GoogleOneSubscriptionSnapshot.from(googleOnePurchases)
                val changes = lastSubscriptionSnapshot?.let(current::compare)
                val persistedChanges = orderHistory.record(googleOnePurchases)
                BillingDiagnostics.event(
                    "GoogleOne",
                    "subscriptions_snapshot",
                    "appPurchases=" + googleOnePurchases.size +
                        " active=" + googleOnePurchases.count { it.purchaseState == Purchase.PurchaseState.PURCHASED } +
                        " previousMissing=" + (changes?.missing ?: -1),
                )
                lastSubscriptionSnapshot = current
                purchaseTrace.record(
                    "manual_subscription_query",
                    BillingClient.BillingResponseCode.OK,
                    googleOnePurchases.flatMap { it.products },
                    googleOnePurchases.size,
                )
                if (persistedChanges?.hasChanges == true) {
                    purchaseTrace.record(
                        "order_observation_changed",
                        count =
                        persistedChanges.added + persistedChanges.missing + persistedChanges.changed,
                    )
                }
                onActivity(id) { showCurrentSubscriptions(it, googleOnePurchases, changes, persistedChanges) }
            }
        }
    }

    fun showEntitlementVerification() {
        BillingDiagnostics.event("GoogleOne", "entitlement_verification_requested")
        startBillingSession(R.string.googleone_querying_subscriptions) { billing, id ->
            fetchPurchases(billing, id) { purchases ->
                val googleOne = purchases.filter { it.packageName == GOOGLE_ONE_PACKAGE }
                onActivity(id) { activity ->
                    showSourceDiagnostics(activity, googleOne, entitlementMode = true)
                }
            }
        }
    }
    private fun captureSubscriptionBaseline(purchases: List<Purchase>) {
        if (lastSubscriptionSnapshot == null) {
            lastSubscriptionSnapshot = GoogleOneSubscriptionSnapshot.from(purchases)
        }
    }
    private fun showCurrentSubscriptions(
        activity: Activity,
        purchases: List<Purchase>,
        changes: GoogleOneSubscriptionSnapshot.Delta?,
        persistedChanges: GoogleOneOrderDiff.Delta?,
    ) {
        val sessionSummary = if (changes == null) {
            text(activity, R.string.googleone_status_first_snapshot)
        } else {
            text(
                activity,
                R.string.googleone_status_delta,
                changes.added,
                changes.missing,
                changes.changed,
                changes.same,
            )
        }
        val summary = sessionSummary + "\n\n" +
            (
                persistedChanges?.let { delta ->
                    text(
                        activity,
                        R.string.googleone_order_history_delta,
                        delta.added,
                        delta.missing,
                        delta.changed,
                        delta.same,
                    )
                } ?: text(activity, R.string.googleone_order_history_first)
                )
        if (purchases.isEmpty()) {
            AlertDialog.Builder(activity)
                .setTitle(text(activity, R.string.googleone_status_title))
                .setMessage(summary + "\n\n" + text(activity, R.string.googleone_status_empty))
                .setNeutralButton(text(activity, R.string.googleone_source_diagnostics)) { _, _ ->
                    showSourceDiagnostics(activity, purchases)
                }
                .setPositiveButton(text(activity, R.string.googleone_ok), null)
                .show()
            return
        }
        val labels = purchases.map { purchase ->
            text(activity, R.string.googleone_subscription_product, purchase.products.joinToString(", "))
        }
        AlertDialog.Builder(activity)
            .setTitle(text(activity, R.string.googleone_status_count, purchases.size))
            .setItems((listOf(summary) + labels).toTypedArray()) { _, index ->
                if (index == 0) {
                    AlertDialog.Builder(activity)
                        .setTitle(text(activity, R.string.googleone_status_title))
                        .setMessage(summary)
                        .setPositiveButton(text(activity, R.string.googleone_ok), null)
                        .show()
                    return@setItems
                }
                val purchase = purchases[index - 1]
                val purchased = purchase.purchaseState == Purchase.PurchaseState.PURCHASED
                val activeText = text(
                    activity,
                    if (purchased) R.string.googleone_status_purchased else R.string.googleone_status_pending,
                )
                val renewText = text(
                    activity,
                    if (purchase.isAutoRenewing) R.string.googleone_status_renewing else R.string.googleone_status_not_renewing,
                )
                val confirmedText = text(
                    activity,
                    if (purchase.isAcknowledged) R.string.googleone_status_acknowledged else R.string.googleone_status_unacknowledged,
                )
                val locale = activity.resources.configuration.locales[0] ?: Locale.getDefault()
                val time = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT, locale)
                    .format(Date(purchase.purchaseTime))
                AlertDialog.Builder(activity)
                    .setTitle(text(activity, R.string.googleone_status_title))
                    .setMessage(
                        text(
                            activity,
                            R.string.googleone_status_details,
                            purchase.products.joinToString(", "),
                            activeText,
                            renewText,
                            confirmedText,
                            time,
                        ),
                    )
                    .setPositiveButton(text(activity, R.string.googleone_ok), null)
                    .show()
            }
            .setNeutralButton(text(activity, R.string.googleone_source_diagnostics)) { _, _ ->
                showSourceDiagnostics(activity, purchases)
            }
            .setNegativeButton(text(activity, R.string.googleone_close), null)
            .show()
    }

    private fun showSourceDiagnostics(
        activity: Activity,
        purchases: List<Purchase>,
        entitlementMode: Boolean = false,
    ) {
        val visibleNow = GoogleOneVisibleEvidence.collect(activity)
        GoogleOneVisibleEvidence.record(activity.applicationContext, visibleNow)
        val retained = GoogleOneVisibleEvidence.load(activity.applicationContext) ?: visibleNow
        val loading = AlertDialog.Builder(activity)
            .setTitle(
                text(
                    activity,
                    if (entitlementMode) {
                        R.string.googleone_entitlement_verification_title
                    } else {
                        R.string.googleone_source_diagnostics
                    },
                ),
            )
            .setMessage(text(activity, R.string.googleone_source_loading))
            .setCancelable(false)
            .show()
        Thread {
            val cache = GoogleOneEvidenceClient.inspectPlayCache(activity.applicationContext)
            val assessment = GoogleOneSubscriptionSourceAssessment.assess(
                purchases.map {
                    GoogleOneSubscriptionSourceAssessment.PurchaseFact(
                        it.products,
                        it.purchaseState,
                        it.isAcknowledged,
                    )
                },
                cache.rows.size,
                cache.available,
                retained.plan,
            )
            activity.runOnUiThread {
                if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                loading.dismiss()
                val message = buildString {
                    append(
                        text(
                            activity,
                            if (assessment.kind == GoogleOneSubscriptionSourceAssessment.Kind.NOTHING_OBSERVED &&
                                !assessment.cacheAvailable
                            ) {
                                R.string.googleone_source_incomplete
                            } else {
                                sourceKindLabel(assessment.kind)
                            },
                        ),
                    )
                    append("\n")
                    append(
                        text(
                            activity,
                            R.string.googleone_source_counts,
                            assessment.playReturned,
                            assessment.playValid,
                            assessment.cacheRows,
                        ),
                    )
                    append("\n").append(
                        text(
                            activity,
                            when {
                                assessment.cacheAvailable -> R.string.googleone_source_cache_available

                                cache.reason.startsWith("HOST_BRIDGE_") ->
                                    R.string.googleone_source_cache_host_blocked

                                else -> R.string.googleone_source_cache_unavailable
                            },
                        ),
                    )
                    append("\n\n").append(text(activity, R.string.googleone_source_page_header))
                    append("\n").append(
                        retained.plan.joinToString("\n").ifBlank {
                            text(activity, R.string.googleone_source_not_observed)
                        },
                    )
                    if (entitlementMode) {
                        append("\n\n").append(text(activity, R.string.googleone_entitlement_storage_header))
                        append("\n").append(
                            retained.storage.joinToString("\n").ifBlank {
                                text(activity, R.string.googleone_source_not_observed)
                            },
                        )
                        append("\n\n").append(text(activity, R.string.googleone_entitlement_benefits_header))
                        append("\n").append(
                            retained.benefits.joinToString("\n").ifBlank {
                                text(activity, R.string.googleone_source_not_observed)
                            },
                        )
                        append("\n\n").append(text(activity, R.string.googleone_entitlement_renewal_unknown))
                    }
                    append("\n\n").append(text(activity, R.string.googleone_source_disclaimer))
                }
                AlertDialog.Builder(activity)
                    .setTitle(
                        text(
                            activity,
                            if (entitlementMode) {
                                R.string.googleone_entitlement_verification_title
                            } else {
                                R.string.googleone_source_diagnostics
                            },
                        ),
                    )
                    .setMessage(message)
                    .setPositiveButton(text(activity, R.string.googleone_ok), null)
                    .apply {
                        if (entitlementMode) {
                            setNeutralButton(text(activity, R.string.googleone_entitlement_open_renewal)) { _, _ ->
                                openPlaySubscriptions(activity)
                            }
                        } else {
                            setNeutralButton(text(activity, R.string.googleone_source_open_play_diagnostics)) { _, _ ->
                                openPlayDiagnostics(activity)
                            }
                        }
                    }
                    .show()
            }
        }.start()
    }

    private fun openPlayDiagnostics(activity: Activity) {
        runCatching {
            activity.startActivity(
                android.content.Intent()
                    .setClassName(
                        "io.github.xiaotong6666.maihoku",
                        "io.github.xiaotong6666.maihoku.features.playstore.PlayDiagnosticsActivity",
                    )
                    .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }
    }

    private fun sourceKindLabel(kind: GoogleOneSubscriptionSourceAssessment.Kind): Int = when (kind) {
        GoogleOneSubscriptionSourceAssessment.Kind.PLAY_VALID_PURCHASE -> R.string.googleone_source_play_valid
        GoogleOneSubscriptionSourceAssessment.Kind.PLAY_NON_FINAL_PURCHASE -> R.string.googleone_source_play_non_final
        GoogleOneSubscriptionSourceAssessment.Kind.CACHE_ONLY -> R.string.googleone_source_cache_only
        GoogleOneSubscriptionSourceAssessment.Kind.PAGE_MEMBERSHIP_ONLY -> R.string.googleone_source_page_only
        GoogleOneSubscriptionSourceAssessment.Kind.PAGE_AND_CACHE_UNVERIFIED -> R.string.googleone_source_page_cache
        GoogleOneSubscriptionSourceAssessment.Kind.NOTHING_OBSERVED -> R.string.googleone_source_none
    }

    private fun showReplacementCandidates(
        activity: Activity,
        id: Int,
        offer: GoogleOneOffer,
        candidates: List<Purchase>,
    ) {
        if (candidates.isEmpty()) {
            AlertDialog.Builder(activity)
                .setTitle(text(activity, R.string.googleone_replace_subscription))
                .setMessage(text(activity, R.string.googleone_no_replaceable_subscription))
                .setPositiveButton(text(activity, R.string.googleone_ok), null)
                .show()
            return
        }
        val labels = candidates.map { purchase ->
            text(activity, R.string.googleone_subscription_product, purchase.products.joinToString(", ")) +
                text(
                    activity,
                    R.string.googleone_subscription_renewal_suffix,
                    text(
                        activity,
                        if (purchase.isAutoRenewing) R.string.googleone_status_renewing else R.string.googleone_status_not_renewing,
                    ),
                )
        }
        AlertDialog.Builder(activity)
            .setTitle(text(activity, R.string.googleone_choose_subscription))
            .setItems(labels.toTypedArray()) { _, index ->
                showReplacementModes(activity, id, offer, candidates[index])
            }
            .setNegativeButton(text(activity, R.string.googleone_cancel), null)
            .show()
    }

    private fun showReplacementModes(
        activity: Activity,
        id: Int,
        offer: GoogleOneOffer,
        oldPurchase: Purchase,
    ) {
        val options = REPLACEMENT_MODES
        val labels = options.map { option ->
            text(activity, option.titleId) + "\n" + text(activity, option.descriptionId)
        }
        AlertDialog.Builder(activity)
            .setTitle(text(activity, R.string.googleone_replace_mode_title))
            .setItems(labels.toTypedArray()) { _, index ->
                val option = options[index]
                val modeName = text(activity, option.titleId)
                AlertDialog.Builder(activity)
                    .setTitle(text(activity, R.string.googleone_confirm_replace_title))
                    .setMessage(
                        text(
                            activity,
                            R.string.googleone_confirm_replace_message_v2,
                            oldPurchase.products.joinToString(", "),
                            offer.product.productId,
                            modeName,
                            describePhases(activity, offer.phases),
                        ),
                    )
                    .setNegativeButton(text(activity, R.string.googleone_cancel), null)
                    .setPositiveButton(text(activity, R.string.googleone_open_checkout)) { _, _ ->
                        recheckAndLaunchReplacement(id, offer, oldPurchase, option.mode)
                    }
                    .show()
            }
            .setNegativeButton(text(activity, R.string.googleone_cancel), null)
            .show()
    }

    private fun recheckAndLaunchReplacement(
        id: Int,
        offer: GoogleOneOffer,
        previous: Purchase,
        replacementMode: Int,
        requireTimeExtensionCandidate: Boolean = false,
    ) {
        if (!isCurrent(id)) return
        val billing = client ?: return
        notice(R.string.googleone_rechecking_subscription)
        fetchPurchases(billing, id) { purchases ->
            val fresh = purchases.firstOrNull { current ->
                GoogleOneReplacementPolicy.isSameActiveSubscription(previous, current) &&
                    (
                        !requireTimeExtensionCandidate ||
                            GoogleOneReplacementPolicy.isTimeExtensionCandidate(current, offer.product.productId)
                        )
            }
            if (fresh == null) {
                failure(id, R.string.googleone_subscription_changed)
                return@fetchPurchases
            }
            onActivity(id) { launchOfficialBilling(it, id, offer, fresh, replacementMode, requireTimeExtensionCandidate) }
        }
    } private companion object {
        const val TAG = "GoogleOneSubscriptions"
        const val GOOGLE_ONE_PACKAGE = "com.google.android.apps.subscriptions.red"
        private data class ItemReplacementMode(val mode: Int, val titleId: Int)

        /** Item-level replacement uses different constants from purchase-level ReplacementMode. */
        private val ITEM_REPLACEMENT_MODES = listOf(
            ItemReplacementMode(
                BillingFlowParams.ProductDetailsParams.SubscriptionProductReplacementParams.ReplacementMode.CHARGE_FULL_PRICE,
                R.string.googleone_mode_full,
            ),
            ItemReplacementMode(
                BillingFlowParams.ProductDetailsParams.SubscriptionProductReplacementParams.ReplacementMode.WITH_TIME_PRORATION,
                R.string.googleone_mode_time,
            ),
            ItemReplacementMode(
                BillingFlowParams.ProductDetailsParams.SubscriptionProductReplacementParams.ReplacementMode.WITHOUT_PRORATION,
                R.string.googleone_mode_no_proration,
            ),
            ItemReplacementMode(
                BillingFlowParams.ProductDetailsParams.SubscriptionProductReplacementParams.ReplacementMode.DEFERRED,
                R.string.googleone_mode_deferred,
            ),
            ItemReplacementMode(
                BillingFlowParams.ProductDetailsParams.SubscriptionProductReplacementParams.ReplacementMode.CHARGE_PRORATED_PRICE,
                R.string.googleone_mode_prorated,
            ),
        )
        private data class ReplacementModeOption(
            val mode: Int,
            val titleId: Int,
            val descriptionId: Int,
        )
        private val REPLACEMENT_MODES = listOf(
            ReplacementModeOption(
                BillingFlowParams.SubscriptionUpdateParams.ReplacementMode.CHARGE_FULL_PRICE,
                R.string.googleone_mode_full,
                R.string.googleone_mode_full_description,
            ),
            ReplacementModeOption(
                BillingFlowParams.SubscriptionUpdateParams.ReplacementMode.WITH_TIME_PRORATION,
                R.string.googleone_mode_time,
                R.string.googleone_mode_time_description,
            ),
            ReplacementModeOption(
                BillingFlowParams.SubscriptionUpdateParams.ReplacementMode.WITHOUT_PRORATION,
                R.string.googleone_mode_no_proration,
                R.string.googleone_mode_no_proration_description,
            ),
            ReplacementModeOption(
                BillingFlowParams.SubscriptionUpdateParams.ReplacementMode.DEFERRED,
                R.string.googleone_mode_deferred,
                R.string.googleone_mode_deferred_description,
            ),
            ReplacementModeOption(
                BillingFlowParams.SubscriptionUpdateParams.ReplacementMode.CHARGE_PRORATED_PRICE,
                R.string.googleone_mode_prorated,
                R.string.googleone_mode_prorated_description,
            ),
        )
    }
}
