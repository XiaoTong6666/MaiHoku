package io.github.xiaotong6666.maihoku.features.googleone.catalog

import android.app.Activity
import android.app.AlertDialog
import android.text.InputType
import android.widget.EditText
import android.widget.Toast
import io.github.xiaotong6666.maihoku.R
import io.github.xiaotong6666.maihoku.features.googleone.query.GoogleOneFoundSkuCache
import io.github.xiaotong6666.maihoku.features.googleone.query.GoogleOneSkuDiffHistory
import io.github.xiaotong6666.maihoku.hook.ModuleResources
import io.github.xiaotong6666.maihoku.MaiHokuLog as Log

/** Catalog selection, cached SKU UI, and local SKU-diff account scope; no BillingClient lifecycle. */
internal class GoogleOneCatalogMenus(
    private val foundSkuCache: GoogleOneFoundSkuCache,
    private val skuDiffHistory: GoogleOneSkuDiffHistory,
    private val onQuery: (List<String>, GoogleOneSkuDiscovery.ScanPreset?) -> Unit,
    private val onNotice: (Int) -> Unit,
) {
    private var lastSkuInput = ""

    fun showSkuDiff(activity: Activity) {
        AlertDialog.Builder(activity)
            .setTitle(text(activity, R.string.googleone_menu_sku_diff))
            .setMessage(
                text(
                    activity,
                    R.string.googleone_sku_scope_current,
                    skuDiffHistory.accountScope() ?: text(activity, R.string.googleone_sku_scope_unset),
                ) + "\n\n" + skuDiffHistory.lastResult(),
            )
            .setPositiveButton(text(activity, R.string.googleone_ok), null)
            .setNeutralButton(text(activity, R.string.googleone_sku_scope_edit)) { _, _ -> showSkuScopeEditor(activity) }
            .show()
    }

    private fun showSkuScopeEditor(activity: Activity) {
        val input = EditText(activity).apply {
            inputType = InputType.TYPE_CLASS_TEXT
            setSingleLine(true)
            setHint(R.string.googleone_sku_scope_hint)
            setText(skuDiffHistory.accountScope().orEmpty())
        }
        AlertDialog.Builder(activity)
            .setTitle(text(activity, R.string.googleone_sku_scope_edit))
            .setMessage(text(activity, R.string.googleone_sku_scope_explanation))
            .setView(input)
            .setNegativeButton(text(activity, R.string.googleone_cancel), null)
            .setPositiveButton(text(activity, R.string.googleone_ok)) { _, _ ->
                if (skuDiffHistory.setAccountScope(input.text.toString().trim())) {
                    showSkuDiff(activity)
                } else {
                    Toast.makeText(activity, R.string.googleone_sku_scope_invalid, Toast.LENGTH_LONG).show()
                }
            }
            .show()
    }
    fun showPaidPresets(activity: Activity) {
        val presets = GoogleOneSkuDiscovery.paidPresets
        AlertDialog.Builder(activity)
            .setTitle(text(activity, R.string.googleone_menu_paid_presets))
            .setItems(presets.toTypedArray()) { _, index ->
                AlertDialog.Builder(activity)
                    .setTitle(presets[index])
                    .setMessage(text(activity, R.string.googleone_paid_presets_warning))
                    .setNegativeButton(text(activity, R.string.googleone_cancel), null)
                    .setPositiveButton(text(activity, R.string.googleone_query_button)) { _, _ ->
                        requestScan(listOf(presets[index]))
                    }
                    .show()
            }
            .setNegativeButton(text(activity, R.string.googleone_cancel), null)
            .show()
    }

    fun showSkuScanMenu(activity: Activity) {
        val presets = listOf(
            GoogleOneSkuDiscovery.ScanPreset.OBSERVED,
            GoogleOneSkuDiscovery.ScanPreset.RESEARCH_ARCHIVE,
            GoogleOneSkuDiscovery.ScanPreset.FREE_TRIAL,
            GoogleOneSkuDiscovery.ScanPreset.DISCOUNT,
            GoogleOneSkuDiscovery.ScanPreset.AI_ULTRA,
            GoogleOneSkuDiscovery.ScanPreset.MIXED,
        )
        val choices = arrayOf(
            text(activity, R.string.googleone_scan_observed),
            text(activity, R.string.googleone_scan_archive),
            text(activity, R.string.googleone_scan_free),
            text(activity, R.string.googleone_scan_discount),
            text(activity, R.string.googleone_scan_ai_ultra),
            text(activity, R.string.googleone_scan_mixed),
        )
        AlertDialog.Builder(activity)
            .setTitle(text(activity, R.string.googleone_menu_scan))
            .setItems(choices) { _, index ->
                val preset = presets[index]
                confirmSkuScan(
                    activity,
                    choices[index],
                    GoogleOneSkuDiscovery.candidates(preset),
                    preset,
                )
            }
            .setNegativeButton(text(activity, R.string.googleone_cancel), null)
            .show()
    }

    fun confirmSkuScan(
        activity: Activity,
        label: String,
        ids: List<String>,
        scanPreset: GoogleOneSkuDiscovery.ScanPreset? = null,
    ) {
        AlertDialog.Builder(activity)
            .setTitle(label)
            .setMessage(
                text(
                    activity,
                    R.string.googleone_scan_confirm,
                    ids.size,
                    (ids.size + GoogleOneSkuParser.BATCH_SIZE - 1) / GoogleOneSkuParser.BATCH_SIZE,
                ),
            )
            .setNegativeButton(text(activity, R.string.googleone_cancel), null)
            .setPositiveButton(text(activity, R.string.googleone_scan_start)) { _, _ -> requestScan(ids, scanPreset) }
            .show()
    }
    fun showCachedSkuFilters(activity: Activity) {
        val entries = foundSkuCache.entries()
        if (entries.isEmpty()) {
            AlertDialog.Builder(activity)
                .setTitle(text(activity, R.string.googleone_menu_cached_skus))
                .setMessage(text(activity, R.string.googleone_cached_empty))
                .setPositiveButton(text(activity, R.string.googleone_ok), null)
                .show()
            return
        }
        val options = arrayOf(
            text(activity, R.string.googleone_cached_filter_all, entries.size),
            text(activity, R.string.googleone_cached_filter_free, entries.count { it.matches(GoogleOneFoundSkuCache.Filter.FREE) }),
            text(activity, R.string.googleone_cached_filter_paid, entries.count { it.matches(GoogleOneFoundSkuCache.Filter.PAID) }),
            text(activity, R.string.googleone_cached_filter_unknown, entries.count { it.matches(GoogleOneFoundSkuCache.Filter.UNCLASSIFIED) }),
            text(activity, R.string.googleone_filter_product),
        )
        AlertDialog.Builder(activity)
            .setTitle(text(activity, R.string.googleone_menu_cached_skus))
            .setItems(options) { _, index ->
                when (index) {
                    0 -> showCachedSkus(activity, GoogleOneFoundSkuCache.Filter.ALL)
                    1 -> showCachedSkus(activity, GoogleOneFoundSkuCache.Filter.FREE)
                    2 -> showCachedSkus(activity, GoogleOneFoundSkuCache.Filter.PAID)
                    3 -> showCachedSkus(activity, GoogleOneFoundSkuCache.Filter.UNCLASSIFIED)
                    4 -> showCachedSkuSearch(activity)
                }
            }
            .setNegativeButton(text(activity, R.string.googleone_close), null)
            .show()
    }

    private fun showCachedSkuSearch(activity: Activity) {
        val input = EditText(activity).apply {
            inputType = InputType.TYPE_CLASS_TEXT
            setSingleLine(true)
            hint = text(activity, R.string.googleone_filter_product_hint)
        }
        AlertDialog.Builder(activity)
            .setTitle(text(activity, R.string.googleone_filter_product))
            .setView(input)
            .setNegativeButton(text(activity, R.string.googleone_cancel), null)
            .setPositiveButton(text(activity, R.string.googleone_filter_button)) { _, _ ->
                showCachedSkus(activity, GoogleOneFoundSkuCache.Filter.ALL, input.text.toString().trim())
            }
            .show()
    }

    private fun showCachedSkus(
        activity: Activity,
        filter: GoogleOneFoundSkuCache.Filter,
        keyword: String = "",
        page: Int = 0,
    ) {
        val items = foundSkuCache.entries(filter, keyword)
        if (items.isEmpty()) {
            AlertDialog.Builder(activity)
                .setTitle(text(activity, R.string.googleone_menu_cached_skus))
                .setMessage(text(activity, R.string.googleone_cached_no_matches))
                .setPositiveButton(text(activity, R.string.googleone_filter_button)) { _, _ -> showCachedSkuFilters(activity) }
                .show()
            return
        }
        val pages = items.chunked(CACHED_PAGE_SIZE)
        val current = page.coerceIn(pages.indices)
        val slice = pages[current]
        val labels = slice.map {
            if (it.freeOfferCount == null || it.paidOfferCount == null) {
                text(activity, R.string.googleone_cached_item_unknown, it.sku, it.offerCount)
            } else {
                text(activity, R.string.googleone_cached_item, it.sku, it.offerCount, it.freeOfferCount, it.paidOfferCount)
            }
        }.toMutableList()
        if (current > 0) labels += text(activity, R.string.googleone_page_previous)
        if (current < pages.lastIndex) labels += text(activity, R.string.googleone_page_next)
        AlertDialog.Builder(activity)
            .setTitle(text(activity, R.string.googleone_cached_title, items.size, current + 1, pages.size))
            .setItems(labels.toTypedArray()) { _, index ->
                when {
                    index < slice.size -> requestScan(listOf(slice[index].sku))
                    current > 0 && index == slice.size -> showCachedSkus(activity, filter, keyword, current - 1)
                    else -> showCachedSkus(activity, filter, keyword, current + 1)
                }
            }
            .setNegativeButton(text(activity, R.string.googleone_filter_button)) { _, _ -> showCachedSkuFilters(activity) }
            .setNeutralButton(text(activity, R.string.googleone_cached_clear)) { _, _ ->
                AlertDialog.Builder(activity)
                    .setTitle(text(activity, R.string.googleone_cached_clear))
                    .setMessage(text(activity, R.string.googleone_cached_clear_confirm))
                    .setNegativeButton(text(activity, R.string.googleone_cancel), null)
                    .setPositiveButton(text(activity, R.string.googleone_ok)) { _, _ -> foundSkuCache.clear() }
                    .show()
            }
            .setPositiveButton(text(activity, R.string.googleone_cached_refresh)) { _, _ ->
                requestScan(items.map { it.sku })
            }
            .show()
    }

    fun showSkuInput(activity: Activity) {
        val input = EditText(activity).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            minLines = 3
            maxLines = 8
            hint = text(activity, R.string.googleone_custom_skus_hint)
            setText(lastSkuInput)
            setSelection(this.text.length)
        }
        AlertDialog.Builder(activity)
            .setTitle(text(activity, R.string.googleone_custom_skus_title))
            .setMessage(text(activity, R.string.googleone_custom_skus_help, GoogleOneSkuParser.MAX_SKUS))
            .setView(input)
            .setNegativeButton(text(activity, R.string.googleone_cancel), null)
            .setPositiveButton(text(activity, R.string.googleone_query_button)) { _, _ ->
                val raw = input.text.toString()
                lastSkuInput = raw
                try {
                    requestScan(GoogleOneSkuParser.parse(raw))
                } catch (error: GoogleOneSkuParser.InvalidInput) {
                    Log.w(TAG, "Invalid SKU input: " + error.message)
                    val messageId = when (error.reason) {
                        GoogleOneSkuParser.InputError.TOO_LONG -> R.string.googleone_sku_error_too_long
                        GoogleOneSkuParser.InputError.EMPTY -> R.string.googleone_sku_error_empty
                        GoogleOneSkuParser.InputError.INVALID_ID -> R.string.googleone_sku_error_invalid
                        GoogleOneSkuParser.InputError.TOO_MANY -> R.string.googleone_sku_error_too_many
                    }
                    onNotice(messageId)
                }
            }
            .show()
    }

    private fun requestScan(ids: List<String>, preset: GoogleOneSkuDiscovery.ScanPreset? = null) = onQuery(ids, preset)

    private fun text(activity: Activity, id: Int, vararg args: Any): String = ModuleResources.text(activity, id, *args)

    private companion object {
        const val TAG = "GoogleOneCatalog"
        const val CACHED_PAGE_SIZE = 24
    }
}
