package io.github.xiaotong6666.maihoku.features.googleone.query

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import io.github.xiaotong6666.maihoku.R
import io.github.xiaotong6666.maihoku.features.googleone.GoogleOneSessionAccess
import io.github.xiaotong6666.maihoku.hook.ModuleResources
import java.text.DateFormat
import java.util.Date
import io.github.xiaotong6666.maihoku.MaiHokuLog as Log

/** Read-only query report and purchase observation dialogs. No BillingClient access. */
internal class GoogleOneDiagnosticsUi(private val host: GoogleOneSessionAccess) {
    private fun text(activity: Activity, resourceId: Int, vararg args: Any) = ModuleResources.text(activity, resourceId, *args)

    fun showPurchaseTrace(activity: Activity, purchaseTrace: GoogleOnePurchaseTrace) {
        val events = purchaseTrace.events()
        val content = if (events.isEmpty()) {
            text(activity, R.string.googleone_trace_empty)
        } else {
            events.takeLast(30).joinToString("\n") { event ->
                val date = DateFormat.getDateTimeInstance().format(Date(event.at))
                date + " · " + event.stage +
                    (event.code?.let { text(activity, R.string.googleone_trace_code, it) } ?: "") +
                    (event.count?.let { text(activity, R.string.googleone_trace_count, it) } ?: "") +
                    (event.request?.let { text(activity, R.string.googleone_trace_request, it) } ?: "") +
                    (event.state?.let { text(activity, R.string.googleone_trace_state, it) } ?: "") +
                    (event.elapsedMs?.let { text(activity, R.string.googleone_trace_elapsed, it) } ?: "") +
                    (if (event.products.isEmpty()) "" else " " + event.products.joinToString(", "))
            }
        }
        AlertDialog.Builder(activity)
            .setTitle(text(activity, R.string.googleone_menu_trace))
            .setMessage(content + "\n\n" + text(activity, R.string.googleone_trace_disclaimer))
            .setNegativeButton(text(activity, R.string.googleone_close), null)
            .setNeutralButton(text(activity, R.string.googleone_cached_clear)) { _, _ -> purchaseTrace.clear() }
            .setPositiveButton(text(activity, R.string.googleone_report_copy)) { _, _ ->
                val clipboard = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                clipboard.setPrimaryClip(ClipData.newPlainText(text(activity, R.string.googleone_trace_clip_label), content))
            }
            .show()
    }

    fun showReport(activity: Activity, report: GoogleOneQueryReport?) {
        if (report == null) {
            AlertDialog.Builder(activity)
                .setTitle(text(activity, R.string.googleone_menu_report))
                .setMessage(text(activity, R.string.googleone_report_empty))
                .setPositiveButton(text(activity, R.string.googleone_ok), null)
                .show()
            return
        }
        val summary = report.summaryCounts()
        val unknown = text(activity, R.string.googleone_report_region_unobserved)
        val region = report.localeRegion.ifBlank { unknown }
        val currencies = report.observedCurrencies().joinToString(", ").ifBlank { unknown }
        val state = when (report.status) {
            "complete" -> R.string.googleone_report_state_complete
            "failed" -> R.string.googleone_report_state_failed
            "canceled" -> R.string.googleone_report_state_canceled
            else -> R.string.googleone_report_state_running
        }
        AlertDialog.Builder(activity)
            .setTitle(text(activity, R.string.googleone_menu_report))
            .setMessage(
                text(
                    activity,
                    R.string.googleone_report_summary,
                    text(activity, state),
                    summary.requested,
                    summary.returned,
                    summary.offers,
                    summary.notReturned,
                    summary.batches,
                ) + "\n" +
                    text(activity, R.string.googleone_report_extra_counts, summary.queried, summary.notQueried, summary.failed, summary.unexpected) +
                    "\n\n" +
                    text(activity, R.string.googleone_report_region_currency, region, currencies) +
                    "\n" +
                    text(activity, R.string.googleone_report_region_disclaimer) +
                    "\n\n" +
                    text(activity, R.string.googleone_report_privacy),
            )
            .setNegativeButton(text(activity, R.string.googleone_close), null)
            .setNeutralButton(text(activity, R.string.googleone_report_copy)) { _, _ ->
                val clipboard = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                clipboard.setPrimaryClip(
                    ClipData.newPlainText(text(activity, R.string.googleone_report_clip_label), report.toJson()),
                )
                host.notice(R.string.googleone_report_copied)
            }
            .setPositiveButton(text(activity, R.string.googleone_report_share)) { _, _ ->
                val send = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_SUBJECT, text(activity, R.string.googleone_report_subject))
                    putExtra(Intent.EXTRA_TEXT, report.toJson())
                }
                try {
                    activity.startActivity(
                        Intent.createChooser(send, text(activity, R.string.googleone_report_share)),
                    )
                } catch (error: Exception) {
                    Log.w(TAG, "Unable to share query report", error)
                    host.notice(R.string.googleone_report_share_failed)
                }
            }
            .show()
    }

    private companion object {
        const val TAG = "GoogleOneDiagnostics"
    }
}
