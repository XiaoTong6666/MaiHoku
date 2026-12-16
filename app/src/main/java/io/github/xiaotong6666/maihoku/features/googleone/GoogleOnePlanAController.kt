package io.github.xiaotong6666.maihoku.features.googleone

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import com.android.billingclient.api.BillingClient
import com.android.billingclient.api.ProductDetails
import com.android.billingclient.api.Purchase
import com.android.billingclient.api.QueryProductDetailsParams
import io.github.xiaotong6666.maihoku.R
import io.github.xiaotong6666.maihoku.features.billing.BillingDiagnostics
import io.github.xiaotong6666.maihoku.features.googleone.billing.GoogleOneItemPlan
import io.github.xiaotong6666.maihoku.features.googleone.billing.GoogleOneOffer
import io.github.xiaotong6666.maihoku.features.googleone.billing.GoogleOnePlanACheckout
import io.github.xiaotong6666.maihoku.features.googleone.billing.GoogleOneReplacementPolicy
import io.github.xiaotong6666.maihoku.features.googleone.billing.OfferPhase
import io.github.xiaotong6666.maihoku.features.googleone.billing.PlanAOfferPolicy
import io.github.xiaotong6666.maihoku.features.googleone.billing.PlanAPurchaseSourceGate
import io.github.xiaotong6666.maihoku.features.googleone.billing.PlanAStageJournal
import io.github.xiaotong6666.maihoku.features.googleone.billing.PlanAStageObservation
import io.github.xiaotong6666.maihoku.hook.ModuleResources
import io.github.xiaotong6666.maihoku.MaiHokuLog as Log

/** Owns Plan A stage selection and its pending journal, not the shared BillingClient. */
internal class GoogleOnePlanAController(
    private val host: GoogleOneSessionAccess,
    context: Context,
) {
    private val planJournal = PlanAStageJournal(context)
    private val client get() = host.billing
    private val activityRef get() = host.activity

    private fun isCurrent(id: Int) = host.isCurrent(id)
    private fun startBillingSession(noticeId: Int, ready: (BillingClient, Int) -> Unit) = host.beginBillingSession(noticeId, ready)
    private fun fetchPurchases(billing: BillingClient, id: Int, callback: (List<Purchase>) -> Unit) = host.fetchPurchases(billing, id, callback)
    private fun onActivity(id: Int, action: (Activity) -> Unit) = host.onActivity(id, action)
    private fun failure(id: Int, resourceId: Int, vararg arguments: Any) = host.failure(id, resourceId, *arguments)
    private fun openPlaySubscriptions(activity: Activity) = host.openPlaySubscriptions(activity)
    private fun describePhases(activity: Activity, phases: List<OfferPhase>) = host.describePhases(activity, phases)
    private fun recordCheckoutLaunch(id: Int, stage: String, code: Int, products: Collection<String>) = host.recordCheckoutLaunch(id, stage, code, products)
    private fun text(activity: Activity, id: Int, vararg args: Any) = ModuleResources.text(activity, id, *args)
    private fun offerFrom(product: ProductDetails, offer: ProductDetails.SubscriptionOfferDetails) = GoogleOneOffer.from(product, offer)

    fun onHostResumed(billing: BillingClient, id: Int) {
        val pending = planJournal.pending() ?: return
        fetchPurchases(billing, id) { purchases ->
            val appOrders = purchases.filter { it.packageName == GOOGLE_ONE_PACKAGE }
            val purchased = appOrders.filter { it.purchaseState == Purchase.PurchaseState.PURCHASED }
            val state = if (!PlanAPurchaseSourceGate.allPlayPurchasesSettled(appOrders.size, purchased.size)) {
                PlanAStageObservation.State.AMBIGUOUS
            } else {
                PlanAStageObservation.reconcile(
                    pending,
                    purchased.map {
                        PlanAStageObservation.Observation(
                            it.products.toSet(),
                            it.isAcknowledged,
                            PlanAStageObservation.tokenFingerprint(it.purchaseToken),
                        )
                    },
                )
            }
            planJournal.recordObservation(pending, state)
            if (state == PlanAStageObservation.State.EXPECTED_OBSERVED &&
                purchased.singleOrNull()?.isAcknowledged == true
            ) {
                planJournal.clear()
                host.notice(R.string.googleone_plan_a_stage_complete, stageLabel(activityRef ?: return@fetchPurchases, pending.stage))
            }
        }
    }

    private fun stageLabel(activity: Activity, stage: String): String {
        val id = when (stage) {
            GoogleOneItemPlan.Stage.INITIAL.name -> R.string.googleone_plan_a_stage_initial
            GoogleOneItemPlan.Stage.ADD_ULTRA.name -> R.string.googleone_plan_a_stage_add_ultra
            GoogleOneItemPlan.Stage.STRIP_BASE.name -> R.string.googleone_plan_a_stage_strip_base
            GoogleOneItemPlan.Stage.FINISHED.name -> R.string.googleone_plan_a_stage_finished
            else -> R.string.googleone_plan_a_stage_unsupported
        }
        return text(activity, id)
    }

    private fun observationLabel(activity: Activity, state: PlanAStageObservation.State): String {
        val id = when (state) {
            PlanAStageObservation.State.NO_PENDING -> R.string.googleone_plan_a_observed_no_pending
            PlanAStageObservation.State.STILL_OLD -> R.string.googleone_plan_a_observed_still_old
            PlanAStageObservation.State.POSSIBLY_DEFERRED -> R.string.googleone_plan_a_observed_possibly_deferred
            PlanAStageObservation.State.EXPECTED_OBSERVED -> R.string.googleone_plan_a_observed_expected_observed
            PlanAStageObservation.State.UNACKNOWLEDGED -> R.string.googleone_plan_a_observed_unacknowledged
            PlanAStageObservation.State.OLD_TOKEN_REUSED -> R.string.googleone_plan_a_observed_old_token_reused
            PlanAStageObservation.State.OTHER_STATE -> R.string.googleone_plan_a_observed_other_state
            PlanAStageObservation.State.AMBIGUOUS -> R.string.googleone_plan_a_observed_ambiguous
        }
        return text(activity, id)
    }

    fun showPlanAPreview() {
        BillingDiagnostics.event("GoogleOne", "plan_a_start")
        startBillingSession(R.string.googleone_querying_subscriptions) { billing, id ->
            fetchPurchases(billing, id) { purchases ->
                val appOrders = purchases.filter { it.packageName == GOOGLE_ONE_PACKAGE }
                val orders = appOrders.filter { it.purchaseState == Purchase.PurchaseState.PURCHASED }
                // A PENDING Play order is not an empty subscription state either.
                if (!PlanAPurchaseSourceGate.allPlayPurchasesSettled(appOrders.size, orders.size)) {
                    failure(id, R.string.googleone_plan_a_ambiguous)
                    return@fetchPurchases
                }
                val current = when {
                    orders.isEmpty() -> emptySet()

                    orders.size == 1 && orders.single().isAcknowledged -> orders.single().products.toSet()

                    else -> {
                        failure(id, R.string.googleone_plan_a_ambiguous)
                        return@fetchPurchases
                    }
                }
                val pending = planJournal.pending()
                val observed = PlanAStageObservation.reconcile(
                    pending,
                    orders.map {
                        PlanAStageObservation.Observation(
                            it.products.toSet(),
                            it.isAcknowledged,
                            PlanAStageObservation.tokenFingerprint(it.purchaseToken),
                        )
                    },
                )
                if (pending != null) {
                    planJournal.recordObservation(pending, observed)
                }
                val resolved = observed == PlanAStageObservation.State.EXPECTED_OBSERVED &&
                    orders.singleOrNull()?.isAcknowledged == true
                if (resolved) {
                    planJournal.clear() // Reset the local Plan A stage after a matching observation.
                }
                val blocked = pending != null && !resolved
                val preview = GoogleOneItemPlan.planNext(current)
                val sourceUnknown = PlanAPurchaseSourceGate.needsExternalSourceCheck(orders.size)
                BillingDiagnostics.event(
                    "GoogleOne",
                    "plan_a_preview",
                    "stage=" + preview.stage +
                        " observed=" + observed + " pending=" + (pending != null) +
                        " sourceUnknown=" + sourceUnknown +
                        " resolved=" + resolved +
                        " oldItems=" + current.size +
                        " newItems=" + preview.nextExpected.size,
                )
                val currentActivity = activityRef ?: return@fetchPurchases
                val message = buildString {
                    append(text(currentActivity, R.string.googleone_plan_a_description))
                    append("\n\n")
                    append(text(currentActivity, R.string.googleone_plan_a_stage_line, stageLabel(currentActivity, preview.stage.name)))
                    append("\n").append(
                        text(
                            currentActivity,
                            R.string.googleone_plan_a_play_purchases_line,
                            current.joinToString().ifBlank { text(currentActivity, R.string.googleone_plan_a_no_purchases) },
                        ),
                    )
                    append("\n").append(
                        text(
                            currentActivity,
                            R.string.googleone_plan_a_expected_line,
                            preview.nextExpected.joinToString().ifBlank { text(currentActivity, R.string.googleone_plan_a_no_items) },
                        ),
                    )
                    if (sourceUnknown) {
                        append("\n\n").append(text(currentActivity, R.string.googleone_plan_a_source_unknown))
                    }
                    if (pending != null) {
                        append("\n\n").append(
                            text(
                                currentActivity,
                                R.string.googleone_plan_a_last_stage_line,
                                stageLabel(currentActivity, pending.stage),
                            ),
                        )
                        append("\n").append(
                            text(
                                currentActivity,
                                R.string.googleone_plan_a_observation_line,
                                observationLabel(currentActivity, observed),
                            ),
                        )
                        if (observed == PlanAStageObservation.State.POSSIBLY_DEFERRED) {
                            append("\n").append(text(currentActivity, R.string.googleone_plan_a_deferred_warning))
                        }
                        append("\n").append(text(currentActivity, R.string.googleone_plan_a_pending_notice))
                    }
                    val history = planJournal.history().takeLast(3)
                    if (history.isNotEmpty()) {
                        append("\n\n").append(text(currentActivity, R.string.googleone_plan_a_history_header))
                        for (row in history) {
                            append("\n").append(
                                text(
                                    currentActivity,
                                    R.string.googleone_plan_a_history_line,
                                    stageLabel(currentActivity, row.stage),
                                    observationLabel(currentActivity, row.state),
                                ),
                            )
                        }
                    }
                    preview.plan?.let { plan ->
                        append("\n\n")
                        for (entry in plan.entries) {
                            val line = when {
                                entry.oldProductId == null -> text(currentActivity, R.string.googleone_plan_a_action_add, entry.productId)

                                !entry.requiresOffer -> text(currentActivity, R.string.googleone_plan_a_action_keep, entry.productId)

                                else -> text(
                                    currentActivity,
                                    R.string.googleone_plan_a_action_replace,
                                    entry.productId,
                                    entry.oldProductId,
                                )
                            }
                            append(line).append("\n")
                        }
                        for (removed in plan.removed) {
                            append(text(currentActivity, R.string.googleone_plan_a_action_remove, removed)).append("\n")
                        }
                    }
                }
                onActivity(id) { activity ->
                    val dialog = AlertDialog.Builder(activity)
                        .setTitle(text(activity, R.string.googleone_menu_plan_a))
                        .setMessage(message)
                        .setPositiveButton(text(activity, R.string.googleone_ok), null)
                    if (blocked) {
                        dialog.setNegativeButton(text(activity, R.string.googleone_plan_a_forget_attempt)) { _, _ ->
                            AlertDialog.Builder(activity)
                                .setMessage(text(activity, R.string.googleone_plan_a_forget_warning))
                                .setNegativeButton(text(activity, R.string.googleone_cancel), null)
                                .setPositiveButton(text(activity, R.string.googleone_ok)) { _, _ -> planJournal.clear() }
                                .show()
                        }
                    } else {
                        preview.plan?.let { plan ->
                            dialog.setNeutralButton(
                                text(
                                    activity,
                                    if (sourceUnknown) {
                                        R.string.googleone_plan_a_check_source
                                    } else {
                                        R.string.googleone_plan_a_prepare
                                    },
                                ),
                            ) { _, _ ->
                                if (sourceUnknown) {
                                    AlertDialog.Builder(activity)
                                        .setTitle(text(activity, R.string.googleone_plan_a_check_source))
                                        .setMessage(text(activity, R.string.googleone_plan_a_source_confirmation))
                                        .setNegativeButton(text(activity, R.string.googleone_cancel), null)
                                        .setNeutralButton(text(activity, R.string.googleone_menu_play_subscriptions)) { _, _ ->
                                            openPlaySubscriptions(activity)
                                        }
                                        .setPositiveButton(text(activity, R.string.googleone_plan_a_no_other_membership)) { _, _ ->
                                            preparePlanStage(id, plan, null, true)
                                        }
                                        .show()
                                } else {
                                    preparePlanStage(id, plan, orders.singleOrNull(), false)
                                }
                            }
                        }
                    }
                    dialog.show()
                }
            }
        }
    }

    private fun preparePlanStage(id: Int, plan: GoogleOneItemPlan.Plan, previous: Purchase?, sourceConfirmed: Boolean) {
        if (!isCurrent(id)) return
        if (!PlanAPurchaseSourceGate.canPrepare(if (previous == null) 0 else 1, sourceConfirmed)) {
            failure(id, R.string.googleone_plan_a_source_unknown)
            return
        }
        BillingDiagnostics.event(
            "GoogleOne",
            "plan_a_prepare",
            "items=" + plan.entries.size + " hasOldPurchase=" + (previous != null),
        )
        val billing = client ?: return
        if (previous != null && (!GoogleOneReplacementPolicy.isReplaceable(previous) || !previous.isAutoRenewing)) {
            failure(id, R.string.googleone_plan_a_changed)
            return
        }
        val requested = plan.entries.map {
            QueryProductDetailsParams.Product.newBuilder()
                .setProductId(it.productId).setProductType(BillingClient.ProductType.SUBS).build()
        }
        try {
            billing.queryProductDetailsAsync(
                QueryProductDetailsParams.newBuilder().setProductList(requested).build(),
            ) { result, details ->
                if (!isCurrent(id)) return@queryProductDetailsAsync
                BillingDiagnostics.event(
                    "GoogleOne",
                    "plan_a_products",
                    "code=" + result.responseCode +
                        " returned=" + details.productDetailsList.size +
                        " unfetched=" + details.unfetchedProductList.size,
                )
                if (result.responseCode != BillingClient.BillingResponseCode.OK) {
                    failure(id, R.string.googleone_offer_refresh_failed, result.responseCode, result.debugMessage)
                    return@queryProductDetailsAsync
                }
                val found = details.productDetailsList.associateBy { it.productId }
                if (!found.keys.containsAll(plan.newProducts)) {
                    failure(id, R.string.googleone_plan_a_unavailable)
                    return@queryProductDetailsAsync
                }
                onActivity(id) { activity ->
                    choosePlanOffers(activity, id, plan, previous, sourceConfirmed, found, 0, emptyMap())
                }
            }
        } catch (error: Exception) {
            Log.w(TAG, "Plan stage query failed", error)
            failure(id, R.string.googleone_checkout_exception, error.javaClass.simpleName)
        }
    }

    private fun choosePlanOffers(
        activity: Activity,
        id: Int,
        plan: GoogleOneItemPlan.Plan,
        previous: Purchase?,
        sourceConfirmed: Boolean,
        found: Map<String, ProductDetails>,
        position: Int,
        chosen: Map<String, GoogleOneOffer>,
    ) {
        if (!isCurrent(id)) return
        if (position == plan.entries.size) {
            confirmPlanCheckout(activity, id, plan, previous, sourceConfirmed, chosen)
            return
        }
        val entry = plan.entries[position]
        if (!entry.requiresOffer) {
            choosePlanOffers(activity, id, plan, previous, sourceConfirmed, found, position + 1, chosen)
            return
        }
        val product = found.getValue(entry.productId)
        val returned = product.subscriptionOfferDetails.orEmpty().map { offerFrom(product, it) }
        // The original plan uses only one-phase paid P1Y/P1M offers, with P1Y first.
        val offers = PlanAOfferPolicy.rankedIndices(
            returned.map {
                if (it.details.offerToken.isBlank()) emptyList() else it.phases
            },
        ).map(returned::get)
        if (offers.isEmpty()) {
            failure(id, R.string.googleone_plan_a_regular_offer_unavailable)
            return
        }
        AlertDialog.Builder(activity)
            .setTitle(text(activity, R.string.googleone_plan_a_choose_offer, entry.productId))
            .setItems(offers.map { it.label(activity) + "\n" + describePhases(activity, it.phases) }.toTypedArray()) { _, index ->
                choosePlanOffers(
                    activity,
                    id,
                    plan,
                    previous,
                    sourceConfirmed,
                    found,
                    position + 1,
                    chosen + (entry.productId to offers[index]),
                )
            }
            .setNegativeButton(text(activity, R.string.googleone_cancel), null)
            .show()
    }

    private fun confirmPlanCheckout(
        activity: Activity,
        id: Int,
        plan: GoogleOneItemPlan.Plan,
        previous: Purchase?,
        sourceConfirmed: Boolean,
        selected: Map<String, GoogleOneOffer>,
    ) {
        val terms = plan.entries.joinToString("\n\n") { entry ->
            entry.productId + if (entry.requiresOffer) {
                "\n" + describePhases(activity, selected.getValue(entry.productId).phases)
            } else {
                "\n" + text(activity, R.string.googleone_plan_a_keep_existing_terms)
            }
        }
        AlertDialog.Builder(activity)
            .setTitle(text(activity, R.string.googleone_menu_plan_a))
            .setMessage(text(activity, R.string.googleone_plan_a_confirm, terms, plan.removed.joinToString().ifBlank { text(activity, R.string.googleone_plan_a_no_items) }))
            .setNegativeButton(text(activity, R.string.googleone_cancel), null)
            .setPositiveButton(text(activity, R.string.googleone_open_checkout)) { _, _ ->
                recheckPlanStage(id, plan, previous, sourceConfirmed, selected)
            }
            .show()
    }

    private fun recheckPlanStage(
        id: Int,
        plan: GoogleOneItemPlan.Plan,
        previous: Purchase?,
        sourceConfirmed: Boolean,
        selected: Map<String, GoogleOneOffer>,
    ) {
        if (!isCurrent(id)) return
        if (!PlanAPurchaseSourceGate.canPrepare(if (previous == null) 0 else 1, sourceConfirmed)) {
            failure(id, R.string.googleone_plan_a_source_unknown)
            return
        }
        if (planJournal.pending() != null) {
            failure(id, R.string.googleone_plan_a_pending_notice)
            return
        }
        BillingDiagnostics.event("GoogleOne", "plan_a_precheckout_check", "items=" + plan.newProducts.size)
        val billing = client ?: return
        GoogleOnePlanACheckout(
            billing = billing,
            plan = plan,
            previous = previous,
            selected = selected,
            isCurrent = { isCurrent(id) },
            queryPurchases = { callback -> fetchPurchases(billing, id, callback) },
            onFailure = { error ->
                when (error) {
                    GoogleOnePlanACheckout.Failure.PurchaseChanged,
                    GoogleOnePlanACheckout.Failure.TermsChanged,
                    -> failure(id, R.string.googleone_plan_a_changed)

                    GoogleOnePlanACheckout.Failure.ProductUnavailable -> failure(id, R.string.googleone_plan_a_unavailable)

                    is GoogleOnePlanACheckout.Failure.OfferRefresh ->
                        failure(id, R.string.googleone_offer_refresh_failed, error.code, error.message)

                    is GoogleOnePlanACheckout.Failure.QueryException ->
                        failure(id, R.string.googleone_checkout_exception, error.name)
                }
            },
            onReady = { ready -> launchPlanStage(id, billing, plan, ready) },
        ).start()
    }

    private fun launchPlanStage(
        id: Int,
        billing: BillingClient,
        plan: GoogleOneItemPlan.Plan,
        ready: GoogleOnePlanACheckout.Ready,
    ) {
        onActivity(id) { activity ->
            if (!host.beginCheckout()) return@onActivity
            try {
                val result = GoogleOnePlanACheckout.launch(billing, activity, plan, ready)
                BillingDiagnostics.event(
                    "GoogleOne",
                    "plan_a_checkout_launched",
                    "code=" + result.responseCode + " items=" + plan.newProducts.size,
                )
                recordCheckoutLaunch(id, "plan_a_checkout_launch", result.responseCode, plan.newProducts)
                if (result.responseCode == BillingClient.BillingResponseCode.OK) {
                    planJournal.record(GoogleOneItemPlan.planNext(plan.oldProducts).stage, plan, ready.previous?.purchaseToken)
                } else {
                    host.endCheckout()
                    failure(id, R.string.googleone_checkout_failed, result.responseCode, result.debugMessage)
                }
            } catch (error: Exception) {
                host.endCheckout()
                Log.e(TAG, "Plan stage checkout failed", error)
                failure(id, R.string.googleone_checkout_exception, error.javaClass.simpleName)
            }
        }
    }

    private companion object {
        const val TAG = "GoogleOnePlanA"
        const val GOOGLE_ONE_PACKAGE = "com.google.android.apps.subscriptions.red"
    }
}
