package io.github.xiaotong6666.maihoku.features.playstore

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.accessibility.AccessibilityManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import io.github.xiaotong6666.maihoku.R
import io.github.xiaotong6666.maihoku.features.billing.PlayBillingCompatibility
import java.text.DateFormat
import java.util.Date

/** User-controlled diagnostics, exported so the Google One injected UI can open it. */
class PlayDiagnosticsActivity : Activity() {
    private lateinit var output: TextView
    private val store by lazy { PlayCheckoutSnapshotStore(this) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val density = resources.displayMetrics.density
        fun dp(value: Int) = (value * density + 0.5f).toInt()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(20), dp(18), dp(18))
        }
        root.addView(
            TextView(this).apply {
                setText(R.string.play_diagnostics_title)
                textSize = 21f
                setTypeface(null, Typeface.BOLD)
            },
        )
        output = TextView(this).apply {
            textSize = 14f
            setPadding(0, dp(18), 0, dp(18))
        }
        root.addView(output)
        fun action(label: Int, perform: () -> Unit) {
            root.addView(
                Button(this).apply {
                    setText(label)
                    setOnClickListener { perform() }
                },
            )
        }
        action(R.string.play_diagnostics_refresh) { refresh() }
        action(R.string.play_diagnostics_accessibility) { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
        action(R.string.play_diagnostics_assist_enable) {
            AlertDialog.Builder(this)
                .setMessage(R.string.play_diagnostics_assist_warning)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(android.R.string.ok) { _, _ ->
                    store.setAssistanceEnabled(true)
                    refresh()
                }
                .show()
        }
        action(R.string.play_diagnostics_assist_disable) {
            store.setAssistanceEnabled(false)
            refresh()
        }
        action(R.string.play_diagnostics_subscriptions) { openUri("https://play.google.com/store/account/subscriptions") }
        action(R.string.play_diagnostics_region) { openUri("https://play.google.com/store/account/settings") }
        action(R.string.play_diagnostics_network) { showResult(PlayEnvironmentInspector.read(this)) }
        action(R.string.play_diagnostics_plan_a_check) { showResult(PlanAEnvironmentInspector.report(this)) }
        action(R.string.play_diagnostics_open_google_one) {
            val intent = packageManager.getLaunchIntentForPackage(PlanAEnvironmentInspector.GOOGLE_ONE)
            if (intent != null) {
                startActivity(intent)
            } else {
                showResult(getString(R.string.play_diagnostics_google_one_missing))
            }
        }
        action(R.string.play_diagnostics_vpn) { startActivity(Intent(Settings.ACTION_VPN_SETTINGS)) }
        action(R.string.play_diagnostics_capabilities) {
            output.setText(R.string.play_diagnostics_capabilities_loading)
            PlayBillingCompatibility.probe(applicationContext) { report ->
                if (!isFinishing && !isDestroyed) showResult(report)
            }
        }
        action(R.string.play_diagnostics_play_ipc) {
            output.setText(R.string.play_diagnostics_cache_loading)
            Thread {
                val report = PlayLibraryClient.inspect(this)
                runOnUiThread { if (!isFinishing && !isDestroyed) showResult(report) }
            }.start()
        }
        action(R.string.play_diagnostics_launch_play) {
            val intent = packageManager.getLaunchIntentForPackage(PlayLibraryProtocol.PLAY_PACKAGE)
            if (intent != null) {
                startActivity(intent)
            } else {
                showResult(getString(R.string.play_diagnostics_play_not_installed))
            }
        }
        action(R.string.play_diagnostics_clear) {
            AlertDialog.Builder(this)
                .setMessage(R.string.play_diagnostics_clear_confirm)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(android.R.string.ok) { _, _ ->
                    store.clear()
                    refresh()
                }
                .show()
        }
        setContentView(ScrollView(this).apply { addView(root) })
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    private fun refresh() {
        val snapshot = store.load()
        val observerEnabled = observerEnabled()
        if (snapshot == null) {
            showResult(
                getString(
                    if (observerEnabled) {
                        R.string.play_diagnostics_observer_enabled
                    } else {
                        R.string.play_diagnostics_observer_disabled
                    },
                ) + "\n\n" + getString(R.string.play_diagnostics_no_snapshot),
            )
            return
        }
        showResult(
            getString(
                if (observerEnabled) {
                    R.string.play_diagnostics_observer_enabled
                } else {
                    R.string.play_diagnostics_observer_disabled
                },
            ) +
                "\n" + getString(R.string.play_diagnostics_last_seen) + ": " +
                DateFormat.getDateTimeInstance().format(Date(snapshot.observedAt)) +
                "\nState: " + snapshot.state +
                "\nPrice candidate: " + listOfNotNull(snapshot.currency, snapshot.amount).joinToString("") +
                "\nSubscribe button: " + snapshot.subscribeButton +
                "\nArchive upgrade probe (visible labels only): " + ArchivedUpgradeProbe.fromSnapshot(snapshot) +
                (snapshot.proration?.let { "\n\n" + it.describe() } ?: "") +
                if (snapshot.diagnosticLabels.isNotEmpty()) {
                    "\n\n" + getString(R.string.play_diagnostics_relevant_labels) +
                        "\n" + snapshot.diagnosticLabels.joinToString("\n") { "• $it" }
                } else {
                    "\n\n" + getString(R.string.play_diagnostics_relevant_labels_missing)
                } +
                "\n\n" + getString(R.string.play_diagnostics_disclaimer),
        )
        if (store.assistanceEnabled()) {
            output.append("\n\n" + getString(R.string.play_diagnostics_assist_armed))
            if (!observerEnabled) {
                output.append("\n" + getString(R.string.play_diagnostics_assist_observer_disabled))
            }
            if (snapshot.state == PlayCheckoutSnapshot.State.CHECKOUT &&
                snapshot.subscribeButton &&
                snapshot.amount == null
            ) {
                output.append("\n" + getString(R.string.play_diagnostics_assist_waiting_amount))
            }
        }
    }

    private fun observerEnabled(): Boolean {
        val manager = getSystemService(AccessibilityManager::class.java)
        return manager.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
            .any {
                it.resolveInfo.serviceInfo.packageName == packageName &&
                    it.resolveInfo.serviceInfo.name == PlayCheckoutAccessibilityService::class.java.name
            }
    }

    private fun showResult(value: String) {
        output.text = value
    }

    private fun openUri(url: String) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (error: Exception) {
            showResult(getString(R.string.play_diagnostics_open_failed, error.javaClass.simpleName))
        }
    }
}
