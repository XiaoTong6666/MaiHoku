package io.github.xiaotong6666.maihoku.features.googleone.catalog

import android.app.Activity
import android.app.AlertDialog
import android.text.InputType
import android.widget.EditText
import io.github.xiaotong6666.maihoku.R
import io.github.xiaotong6666.maihoku.features.googleone.GoogleOneSessionAccess
import io.github.xiaotong6666.maihoku.features.googleone.billing.ArchivedMegaCartPlanner
import io.github.xiaotong6666.maihoku.features.googleone.billing.ArchivedProUltraStackPlanner
import io.github.xiaotong6666.maihoku.features.googleone.billing.ArchivedTrialPolicy
import io.github.xiaotong6666.maihoku.features.googleone.billing.GoogleOneArchiveBundlePlanner
import io.github.xiaotong6666.maihoku.features.googleone.billing.GoogleOneMultiCartPolicy
import io.github.xiaotong6666.maihoku.features.googleone.billing.GoogleOneOffer
import io.github.xiaotong6666.maihoku.hook.ModuleResources

/** Owns offer filters, pagination and confirmation UI; checkout is delegated to the session. */
internal class GoogleOneOfferMenus(
    private val host: GoogleOneSessionAccess,
    private val getProductCount: () -> Int,
    private val onMultiCartCheckout: (
        Int,
        List<GoogleOneOffer>,
        GoogleOneMultiCartPolicy.Rules,
        String,
    ) -> Unit,
    private val onManualTrialStage: (Activity, Int, List<GoogleOneOffer>) -> Unit,
    private val onSubscriptionActions: (Activity, Int, GoogleOneOffer) -> Unit,
) {
    private var scanPreset: GoogleOneSkuDiscovery.ScanPreset? = null
    private var rawOfferOrder: List<GoogleOneOffer> = emptyList()
    private var rawOfferRequestId: Int? = null

    fun beginScan(preset: GoogleOneSkuDiscovery.ScanPreset?) {
        scanPreset = preset
        rawOfferOrder = emptyList()
        rawOfferRequestId = null
    }

    fun rememberRawOffers(id: Int, offers: List<GoogleOneOffer>) {
        rawOfferOrder = offers
        rawOfferRequestId = id
    }

    fun clear() {
        rawOfferOrder = emptyList()
        rawOfferRequestId = null
        scanPreset = null
    }

    private fun text(activity: Activity, id: Int, vararg args: Any) = ModuleResources.text(activity, id, *args)
    private fun isCurrent(id: Int) = host.isCurrent(id)
    private fun describePhases(activity: Activity, phases: List<io.github.xiaotong6666.maihoku.features.googleone.billing.OfferPhase>) = host.describePhases(activity, phases)

    fun showOfferFilters(
        activity: Activity,
        id: Int,
        offers: List<GoogleOneOffer>,
        searchedCount: Int,
    ) {
        if (!isCurrent(id)) return
        if (offers.isEmpty()) {
            AlertDialog.Builder(activity)
                .setTitle(text(activity, R.string.googleone_offers_title))
                .setMessage(text(activity, R.string.googleone_offers_empty_count, searchedCount))
                .setPositiveButton(text(activity, R.string.googleone_ok), null)
                .setNeutralButton(text(activity, R.string.googleone_menu_report)) { _, _ ->
                    host.showReport(activity)
                }
                .show()
            return
        }
        val free: (GoogleOneOffer) -> Boolean = if (GoogleOneSkuDiscovery.highlightAnyFreePhase(scanPreset)) {
            { offer -> offer.phases.any { it.amountMicros == 0L } }
        } else {
            { offer -> offer.isFreeTrial }
        }
        val categories = arrayOf(
            text(activity, R.string.googleone_filter_all, offers.size),
            text(activity, R.string.googleone_filter_free, offers.count(free)),
            text(activity, R.string.googleone_filter_paid, offers.count { !free(it) }),
            text(activity, R.string.googleone_filter_product),
            text(activity, R.string.googleone_filter_family),
            text(activity, R.string.googleone_currency_overview),
            text(activity, R.string.googleone_multi_cart_entry),
            text(activity, R.string.googleone_archive_megacart),
            text(activity, R.string.googleone_filter_trial_archive),
            text(activity, R.string.googleone_archive_trial_pack_preview),
            text(activity, R.string.googleone_archive_pro_ultra_preview),
        )
        AlertDialog.Builder(activity)
            .setTitle(
                text(
                    activity,
                    R.string.googleone_offers_query_count,
                    searchedCount,
                    getProductCount(),
                    offers.size,
                ),
            )
            .setItems(categories) { _, index ->
                when (index) {
                    0 -> showOfferPage(activity, id, offers, offers, searchedCount, 0)
                    1 -> showOfferPage(activity, id, offers, offers.filter(free), searchedCount, 0)
                    2 -> showOfferPage(activity, id, offers, offers.filterNot(free), searchedCount, 0)
                    3 -> showOfferProductFilter(activity, id, offers, searchedCount)
                    4 -> showOfferFamilyFilter(activity, id, offers, searchedCount)
                    5 -> showCurrencyOverview(activity, offers)
                    6 -> showMultiCartSelector(activity, id, offers)
                    7 -> showArchivedMegaCart(activity, id, offers)
                    8 -> showArchivedTrialSelection(activity, id, offers, searchedCount)
                    9 -> showTrialPackPreview(activity, offers)
                    10 -> showProUltraPreview(activity, id, offers)
                }
            }
            .setNegativeButton(text(activity, R.string.googleone_close), null)
            .setNeutralButton(text(activity, R.string.googleone_menu_report)) { _, _ ->
                host.showReport(activity)
            }
            .show()
    }

    private fun showTrialPackPreview(activity: Activity, offers: List<GoogleOneOffer>) {
        val plan = GoogleOneArchiveBundlePlanner.trialPack(offers.map(::plannerCandidate))
        val selected = plan.selectedIndices.map(offers::get)
        val message = buildString {
            append(text(activity, R.string.googleone_archive_bundle_readonly))
            append("\n\n")
            append(
                selected.joinToString("\n") { it.product.productId }.ifBlank {
                    text(activity, R.string.googleone_filter_empty)
                },
            )
            if (plan.excludedProducts.isNotEmpty()) {
                append("\n\n").append(
                    text(activity, R.string.googleone_archive_bundle_excluded, plan.excludedProducts.joinToString()),
                )
            }
            if (plan.omittedIndices.isNotEmpty()) {
                append("\n").append(
                    text(activity, R.string.googleone_archive_bundle_omitted, plan.omittedIndices.size),
                )
            }
        }
        AlertDialog.Builder(activity)
            .setTitle(text(activity, R.string.googleone_archive_trial_pack_preview))
            .setMessage(message)
            .setNegativeButton(text(activity, R.string.googleone_close), null)
            .setPositiveButton(text(activity, R.string.googleone_manual_trial_start)) { _, _ ->
                onManualTrialStage(activity, rawOfferRequestId ?: return@setPositiveButton, offers)
            }
            .show()
    }

    private fun showArchivedMegaCart(activity: Activity, id: Int, offers: List<GoogleOneOffer>) {
        val choices = arrayOf(
            text(activity, R.string.googleone_archive_megacart_safe),
            text(activity, R.string.googleone_archive_megacart_all),
        )
        AlertDialog.Builder(activity)
            .setTitle(text(activity, R.string.googleone_archive_megacart))
            .setItems(choices) { _, index ->
                showArchivedMegaCartPlan(activity, id, offers, safe = index == 0)
            }
            .setNegativeButton(text(activity, R.string.googleone_close), null)
            .show()
    }

    private fun showArchivedMegaCartPlan(
        activity: Activity,
        id: Int,
        offers: List<GoogleOneOffer>,
        safe: Boolean,
    ) {
        val plan = ArchivedMegaCartPlanner.plan(offers.map(::megaCartCandidate), safe)
        val selected = plan.selectedIndices.map(offers::get)
        val message = buildString {
            append(
                text(
                    activity,
                    if (safe) {
                        R.string.googleone_archive_megacart_safe_explain
                    } else {
                        R.string.googleone_archive_megacart_all_explain
                    },
                ),
            )
            append("\n\n")
            append(
                selected.joinToString("\n") {
                    it.product.productId + " / " + (it.details.offerId ?: it.details.basePlanId)
                }.ifBlank { text(activity, R.string.googleone_filter_empty) },
            )
            if (plan.fallbackProducts.isNotEmpty()) {
                append("\n\n").append(
                    text(
                        activity,
                        R.string.googleone_archive_megacart_fallback,
                        plan.fallbackProducts.joinToString(),
                    ),
                )
            }
            if (plan.missingProducts.isNotEmpty()) {
                append("\n\n").append(
                    text(
                        activity,
                        R.string.googleone_archive_megacart_missing,
                        plan.missingProducts.joinToString(),
                    ),
                )
            }
        }
        AlertDialog.Builder(activity)
            .setTitle(
                text(
                    activity,
                    if (safe) R.string.googleone_archive_megacart_safe else R.string.googleone_archive_megacart_all,
                ),
            )
            .setMessage(message)
            .setNegativeButton(text(activity, R.string.googleone_close), null)
            .apply {
                if (selected.isNotEmpty()) {
                    setPositiveButton(text(activity, R.string.googleone_checkout)) { _, _ ->
                        showMultiCartConfirmation(
                            activity,
                            id,
                            selected,
                            GoogleOneMultiCartPolicy.Rules(
                                minItems = 1,
                                maxItems = 12,
                                requireSameRecurringPeriod = false,
                            ),
                            if (safe) "archive_megacart_safe" else "archive_megacart_all",
                        )
                    }
                }
            }
            .show()
    }

    private fun showProUltraPreview(activity: Activity, id: Int, offers: List<GoogleOneOffer>) {
        val plan = ArchivedProUltraStackPlanner.plan(offers.map(::plannerCandidate))
        val selected = plan.orderedIndices.map(offers::get)
        val message = buildString {
            append(text(activity, R.string.googleone_archive_pro_ultra_explain))
            append("\n\n")
            if (plan.orderedIndices.isEmpty()) {
                append(text(activity, R.string.googleone_filter_empty))
            } else {
                append(plan.orderedIndices.joinToString("\n") { offers[it].product.productId })
            }
            if (plan.ultraIndex == null) {
                append("\n\n").append(text(activity, R.string.googleone_archive_ultra_not_returned))
            }
            if (plan.excludedProducts.isNotEmpty()) {
                append("\n\n").append(
                    text(activity, R.string.googleone_archive_bundle_excluded, plan.excludedProducts.joinToString()),
                )
            }
        }
        AlertDialog.Builder(activity)
            .setTitle(text(activity, R.string.googleone_archive_pro_ultra_preview))
            .setMessage(message)
            .setNegativeButton(text(activity, R.string.googleone_close), null)
            .apply {
                if (plan.ultraIndex != null && selected.size >= 2) {
                    setPositiveButton(text(activity, R.string.googleone_archive_pro_ultra_checkout)) { _, _ ->
                        showMultiCartConfirmation(
                            activity,
                            id,
                            selected,
                            GoogleOneMultiCartPolicy.Rules(
                                minItems = 2,
                                maxItems = 18,
                                requireSameRecurringPeriod = false,
                            ),
                            "archive_pro_ultra_stack",
                        )
                    }
                }
            }
            .show()
    }

    private fun plannerCandidate(offer: GoogleOneOffer) = GoogleOneArchiveBundlePlanner.Candidate(
        offer.product.productId,
        offer.details.offerToken.isNotBlank(),
        offer.phases,
    )

    private fun megaCartCandidate(offer: GoogleOneOffer) = ArchivedMegaCartPlanner.Candidate(
        offer.product.productId,
        offer.details.offerId,
        offer.details.offerToken.isNotBlank(),
        offer.phases,
    )

    private fun showOfferFamilyFilter(activity: Activity, id: Int, offers: List<GoogleOneOffer>, searchedCount: Int) {
        val groups = offers.groupBy { GoogleOneSkuCatalog.familyLabel(activity, it.product.productId) }
            .toSortedMap()
        AlertDialog.Builder(activity)
            .setTitle(text(activity, R.string.googleone_filter_family))
            .setItems(groups.map { (name, entries) -> text(activity, R.string.googleone_offer_family_count, name, entries.size) }.toTypedArray()) { _, index ->
                val filtered = groups.values.elementAt(index)
                showOfferPage(activity, id, offers, filtered, searchedCount, 0)
            }
            .setNegativeButton(text(activity, R.string.googleone_cancel), null)
            .show()
    }

    private fun showCurrencyOverview(activity: Activity, offers: List<GoogleOneOffer>) {
        val groups = offers.groupBy { item -> item.phases.lastOrNull()?.currencyCode?.ifBlank { "?" } ?: "?" }
            .toSortedMap()
        val lines = groups.map { (currency, entries) ->
            text(activity, R.string.googleone_currency_summary_row, currency, entries.map { it.product.productId }.distinct().size, entries.size)
        }.joinToString("\n")
        AlertDialog.Builder(activity)
            .setTitle(text(activity, R.string.googleone_currency_overview))
            .setMessage(lines + "\n\n" + text(activity, R.string.googleone_currency_notice))
            .setPositiveButton(text(activity, R.string.googleone_ok), null)
            .show()
    }

    private fun showArchivedTrialSelection(activity: Activity, id: Int, offers: List<GoogleOneOffer>, searchedCount: Int) {
        val originalOrder = if (rawOfferRequestId == id) rawOfferOrder else offers
        val result = ArchivedTrialPolicy.select(
            originalOrder.map { offer ->
                ArchivedTrialPolicy.Candidate(offer.product.productId, offer.details.offerToken.isNotBlank(), offer.phases)
            },
        )
        val selected = result.matchedIndices.map(originalOrder::get)
        val summary = buildString {
            append(text(activity, R.string.googleone_archive_trial_summary, selected.size, result.excludedMonths.size))
            if (result.excludedMonths.isNotEmpty()) {
                append("\n\n")
                append(text(activity, R.string.googleone_archive_trial_excluded_line, result.excludedMonths.joinToString()))
            }
            append("\n\n").append(text(activity, R.string.googleone_archive_trial_disclaimer))
        }
        AlertDialog.Builder(activity)
            .setTitle(text(activity, R.string.googleone_filter_trial_archive))
            .setMessage(summary)
            .setNegativeButton(text(activity, R.string.googleone_close), null)
            .setNeutralButton(text(activity, R.string.googleone_multi_cart_entry)) { _, _ ->
                showMultiCartSelector(activity, id, selected)
            }
            .setPositiveButton(text(activity, R.string.googleone_ok)) { _, _ ->
                showOfferPage(activity, id, offers, selected, searchedCount, 0)
            }
            .show()
    }

    private fun showMultiCartSelector(activity: Activity, id: Int, offers: List<GoogleOneOffer>) {
        if (!isCurrent(id)) return
        val displayed = offers.take(MULTI_CART_MAX_OPTIONS)
        val selected = BooleanArray(displayed.size)
        AlertDialog.Builder(activity)
            .setTitle(text(activity, R.string.googleone_multi_cart_select_title))
            .setMultiChoiceItems(displayed.map { it.label(activity) }.toTypedArray(), selected) { _, index, checked ->
                selected[index] = checked
            }
            .setNegativeButton(text(activity, R.string.googleone_cancel), null)
            .setPositiveButton(text(activity, R.string.googleone_ok)) { _, _ ->
                val picks = displayed.filterIndexed { index, _ -> selected[index] }
                val issue = GoogleOneMultiCartPolicy.check(
                    picks.map { item ->
                        GoogleOneMultiCartPolicy.Item(
                            item.product.productId,
                            GoogleOneMultiCartPolicy.recurringPeriod(item.phases),
                            item.phases.size,
                        )
                    },
                )
                if (issue != null) {
                    AlertDialog.Builder(activity)
                        .setTitle(text(activity, R.string.googleone_multi_cart_select_title))
                        .setMessage(text(activity, R.string.googleone_multi_cart_invalid, issue.name))
                        .setPositiveButton(text(activity, R.string.googleone_ok), null)
                        .show()
                } else {
                    showMultiCartConfirmation(
                        activity,
                        id,
                        picks,
                        GoogleOneMultiCartPolicy.Rules(),
                        "custom_multi_checkout",
                    )
                }
            }
            .show()
    }

    private fun showMultiCartConfirmation(
        activity: Activity,
        id: Int,
        items: List<GoogleOneOffer>,
        rules: GoogleOneMultiCartPolicy.Rules,
        stage: String,
    ) {
        val preflight = GoogleOneMultiCartPolicy.preflight(
            items.map {
                GoogleOneMultiCartPolicy.OfferTerms(
                    it.product.productId,
                    it.details.offerId ?: it.details.basePlanId,
                    it.phases,
                )
            },
            rules,
        )
        val terms = preflight.lines.joinToString("\n\n")
        val warning = buildString {
            if (preflight.mixedCurrencies) {
                append("\n\n").append(
                    text(
                        activity,
                        R.string.googleone_multi_cart_currency_warning,
                        preflight.currencies.joinToString(),
                    ),
                )
            }
            append("\n\n").append(text(activity, R.string.googleone_multi_cart_support_unverified))
        }
        AlertDialog.Builder(activity)
            .setTitle(text(activity, R.string.googleone_multi_cart_title))
            .setMessage(text(activity, R.string.googleone_multi_cart_confirm, terms) + warning)
            .setNegativeButton(text(activity, R.string.googleone_cancel), null)
            .setPositiveButton(text(activity, R.string.googleone_checkout)) { _, _ ->
                onMultiCartCheckout(id, items, rules, stage)
            }
            .show()
    }
    private fun showOfferProductFilter(
        activity: Activity,
        id: Int,
        offers: List<GoogleOneOffer>,
        searchedCount: Int,
    ) {
        val input = EditText(activity).apply {
            inputType = InputType.TYPE_CLASS_TEXT
            setSingleLine(true)
            hint = text(activity, R.string.googleone_filter_product_hint)
        }
        AlertDialog.Builder(activity)
            .setTitle(text(activity, R.string.googleone_filter_product))
            .setView(input)
            .setNegativeButton(text(activity, R.string.googleone_cancel), null)
            .setPositiveButton(text(activity, R.string.googleone_ok)) { _, _ ->
                val keyword = input.text.toString().trim()
                showOfferPage(
                    activity,
                    id,
                    offers,
                    offers.filter { keyword.isEmpty() || it.product.productId.contains(keyword, ignoreCase = true) },
                    searchedCount,
                    0,
                )
            }
            .show()
    }

    private fun showOfferPage(
        activity: Activity,
        id: Int,
        allOffers: List<GoogleOneOffer>,
        filtered: List<GoogleOneOffer>,
        searchedCount: Int,
        page: Int,
    ) {
        if (!isCurrent(id)) return
        if (filtered.isEmpty()) {
            AlertDialog.Builder(activity)
                .setTitle(text(activity, R.string.googleone_offers_title))
                .setMessage(text(activity, R.string.googleone_filter_empty))
                .setNegativeButton(text(activity, R.string.googleone_back)) { _, _ ->
                    showOfferFilters(activity, id, allOffers, searchedCount)
                }
                .show()
            return
        }
        val start = page * OFFER_PAGE_SIZE
        val end = minOf(start + OFFER_PAGE_SIZE, filtered.size)
        val displayed = filtered.subList(start, end)
        val previous = page > 0
        val next = end < filtered.size
        val entries = buildList {
            if (previous) add(text(activity, R.string.googleone_page_previous))
            addAll(displayed.map { it.label(activity) })
            if (next) add(text(activity, R.string.googleone_page_next))
        }
        AlertDialog.Builder(activity)
            .setTitle(
                text(
                    activity,
                    R.string.googleone_offers_page,
                    filtered.size,
                    page + 1,
                    (filtered.size + OFFER_PAGE_SIZE - 1) / OFFER_PAGE_SIZE,
                ),
            )
            .setItems(entries.toTypedArray()) { _, index ->
                if (!isCurrent(id)) return@setItems
                when {
                    previous && index == 0 -> showOfferPage(activity, id, allOffers, filtered, searchedCount, page - 1)

                    next && index == entries.lastIndex -> showOfferPage(activity, id, allOffers, filtered, searchedCount, page + 1)

                    else -> {
                        val offer = displayed[index - if (previous) 1 else 0]
                        showOfferDetail(activity, id, offer) {
                            showOfferPage(activity, id, allOffers, filtered, searchedCount, page)
                        }
                    }
                }
            }
            .setNegativeButton(text(activity, R.string.googleone_close), null)
            .setNeutralButton(text(activity, R.string.googleone_filter_button)) { _, _ ->
                showOfferFilters(activity, id, allOffers, searchedCount)
            }
            .show()
    }

    private fun showOfferDetail(activity: Activity, id: Int, offer: GoogleOneOffer, onBack: () -> Unit) {
        val message = buildString {
            append(text(activity, R.string.googleone_product_line, offer.product.productId))
            append(text(activity, R.string.googleone_product_title_line, offer.product.title))
            append(text(activity, R.string.googleone_product_family_line, GoogleOneSkuCatalog.familyLabel(activity, offer.product.productId)))
            append(text(activity, R.string.googleone_candidate_source_line, GoogleOneSkuCatalog.sourceLabel(activity, offer.product.productId)))
            append(
                text(
                    activity,
                    R.string.googleone_offer_id_line,
                    offer.details.offerId ?: text(activity, R.string.googleone_base_plan),
                ),
            )
            append(text(activity, R.string.googleone_plan_id_line, offer.details.basePlanId))
            append(text(activity, R.string.googleone_pricing_header))
            append(describePhases(activity, offer.phases))
            append(text(activity, R.string.googleone_eligibility_notice))
        }
        val dialog = AlertDialog.Builder(activity)
            .setTitle(text(activity, R.string.googleone_details_title))
            .setMessage(message)
            .setNegativeButton(text(activity, R.string.googleone_back)) { _, _ -> onBack() }
        dialog.setPositiveButton(text(activity, R.string.googleone_checkout)) { _, _ ->
            AlertDialog.Builder(activity)
                .setTitle(text(activity, R.string.googleone_confirm_title))
                .setMessage(
                    text(
                        activity,
                        R.string.googleone_confirm_offer_message,
                        offer.product.productId,
                        describePhases(activity, offer.phases),
                    ),
                )
                .setNegativeButton(text(activity, R.string.googleone_cancel), null)
                .setPositiveButton(text(activity, R.string.googleone_open_checkout)) { _, _ ->
                    host.launchOfficialBilling(activity, id, offer)
                }
                .show()
        }
        dialog.setNeutralButton(text(activity, R.string.googleone_subscription_actions)) { _, _ ->
            onSubscriptionActions(activity, id, offer)
        }
        dialog.show()
    } private companion object {
        const val OFFER_PAGE_SIZE = 25
        const val MULTI_CART_MAX_OPTIONS = 80
    }
}
