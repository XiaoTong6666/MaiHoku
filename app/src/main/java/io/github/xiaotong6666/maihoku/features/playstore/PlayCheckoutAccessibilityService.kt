package io.github.xiaotong6666.maihoku.features.playstore

import android.accessibilityservice.AccessibilityService
import android.graphics.Color
import android.graphics.PixelFormat
import android.os.Build
import android.view.Gravity
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Button
import android.widget.Toast
import io.github.xiaotong6666.maihoku.R
import io.github.xiaotong6666.maihoku.features.billing.BillingDiagnostics
import io.github.xiaotong6666.maihoku.features.googleone.GoogleOneVisibleEvidence

/** Observes the Play checkout and handles the user's one-shot assistant action. */
class PlayCheckoutAccessibilityService : AccessibilityService() {
    private lateinit var store: PlayCheckoutSnapshotStore
    private var assistButton: Button? = null
    private lateinit var probeObservation: UpgradeProbeObservationSession
    private val windows by lazy { getSystemService(WINDOW_SERVICE) as WindowManager }

    override fun onServiceConnected() {
        super.onServiceConnected()
        store = PlayCheckoutSnapshotStore(this)
        probeObservation = UpgradeProbeObservationSession(this)
        BillingDiagnostics.event("PlayObserver", "connected", "enabled=true")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val packageName = event?.packageName?.toString()
        if (packageName == GOOGLE_ONE_PACKAGE) {
            hideAssistant()
            val labels = visibleLabels(GOOGLE_ONE_PACKAGE)
            if (labels.isNotEmpty()) {
                GoogleOneVisibleEvidence.record(
                    this,
                    GoogleOneVisibleEvidence.fromLabels(labels),
                )
                BillingDiagnostics.event(
                    "PlayObserver",
                    "googleone_visible_evidence",
                    "labels=" + labels.size,
                )
            }
            return
        }
        if (packageName != PLAY_PACKAGE) {
            if (event?.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED ||
                event?.eventType == AccessibilityEvent.TYPE_WINDOWS_CHANGED
            ) {
                hideAssistant()
            }
            return
        }
        val labels = visibleLabels(PLAY_PACKAGE)
        if (labels.isNotEmpty()) {
            val snapshot = PlayCheckoutSnapshot.analyze(labels)
            if (store.save(snapshot)) {
                BillingDiagnostics.event(
                    "PlayObserver",
                    "snapshot",
                    "state=" + snapshot.state +
                        " amountPresent=" + (snapshot.amount != null) +
                        " currency=" + (snapshot.currency ?: "none") +
                        " subscribeButton=" + snapshot.subscribeButton,
                )
            }
            observeUpgradeProbe(snapshot, labels)
            if (probeObservation.active() == null && store.assistanceEnabled() &&
                snapshot.state == PlayCheckoutSnapshot.State.CHECKOUT &&
                snapshot.subscribeButton && snapshot.amount != null
            ) {
                showAssistant()
            } else {
                hideAssistant()
            }
        } else {
            hideAssistant()
        }
    }

    private fun visibleLabels(expectedPackage: String): List<String> {
        val root = rootInActiveWindow ?: return emptyList()
        if (root.packageName?.toString() != expectedPackage) return emptyList()
        val labels = ArrayList<String>()
        val nodes = ArrayDeque<AccessibilityNodeInfo>()
        nodes.add(root)
        var count = 0
        while (nodes.isNotEmpty() && count++ < 200) {
            val node = nodes.removeFirst()
            if (node.isPassword) continue
            addLabel(labels, node.text)
            addLabel(labels, node.contentDescription)
            addLabel(labels, node.hintText)
            if (Build.VERSION.SDK_INT >= 30) addLabel(labels, node.stateDescription)
            if (Build.VERSION.SDK_INT >= 28) {
                addLabel(labels, node.paneTitle)
                addLabel(labels, node.tooltipText)
            }
            for (i in 0 until node.childCount) node.getChild(i)?.let(nodes::addLast)
        }
        return labels
    }

    private fun addLabel(labels: MutableList<String>, value: CharSequence?) {
        value?.toString()?.trim()?.takeIf { it.isNotBlank() && it !in labels }?.let(labels::add)
    }

    private fun observeUpgradeProbe(snapshot: PlayCheckoutSnapshot, labels: List<String>) {
        val active = probeObservation.active() ?: return
        if (snapshot.observedAt < active.since) return
        hideAssistant()
        val status = ArchivedUpgradeProbe.observationStatus(snapshot, labels) ?: return
        probeObservation.finish(active.id, status, snapshot)
    }

    /**
     * One user tap on our labelled overlay triggers exactly one native Play button action.
     * This does not auto-approve authentication, retry failures, or enter credentials.
     */
    private fun assistSubscriptionClick() {
        if (!store.assistanceEnabled()) return
        store.setAssistanceEnabled(false)
        hideAssistant()
        BillingDiagnostics.event("PlayObserver", "assist_consumed", "singleAttempt=true")
        val root = rootInActiveWindow ?: return
        if (root.packageName?.toString() != PLAY_PACKAGE) return
        val labels = ArrayList<String>()
        val matches = ArrayList<AccessibilityNodeInfo>()
        val pending = ArrayDeque<AccessibilityNodeInfo>()
        pending.add(root)
        var visited = 0
        while (pending.isNotEmpty() && visited++ < 200) {
            val node = pending.removeFirst()
            if (node.isPassword) continue
            node.text?.toString()?.let { labels.add(it) }
            val name = node.text?.toString()?.trim() ?: node.contentDescription?.toString()?.trim().orEmpty()
            if (name.equals("Subscribe", true) || name == "订阅" ||
                name.equals("Start free trial", true) || name == "开始免费试用"
            ) {
                var clickable: AccessibilityNodeInfo? = node
                repeat(4) {
                    if (clickable?.isClickable != true) clickable = clickable?.parent
                }
                if (clickable?.isClickable == true && clickable?.isEnabled == true) {
                    matches.add(clickable!!)
                }
            }
            for (i in 0 until node.childCount) node.getChild(i)?.let(pending::addLast)
        }
        val snapshot = PlayCheckoutSnapshot.analyze(labels)
        if (snapshot.state != PlayCheckoutSnapshot.State.CHECKOUT || snapshot.amount == null ||
            matches.distinct().size != 1 || !matches.first().performAction(AccessibilityNodeInfo.ACTION_CLICK)
        ) {
            BillingDiagnostics.event("PlayObserver", "assist_blocked", "matches=" + matches.size)
            Toast.makeText(this, R.string.play_assist_no_unique_button, Toast.LENGTH_LONG).show()
        } else {
            BillingDiagnostics.event("PlayObserver", "assist_clicked", "matches=1")
        }
    }

    private fun showAssistant() {
        if (assistButton != null) return
        val button = Button(this).apply {
            setText(R.string.play_assist_click_once)
            setTextColor(Color.BLACK)
            setOnClickListener { assistSubscriptionClick() }
        }
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.END
            x = 16
            y = 80
        }
        try {
            windows.addView(button, params)
            assistButton = button
            BillingDiagnostics.event("PlayObserver", "assist_overlay_shown")
        } catch (_: Exception) {
            // No overlay permission/capability: Play's native button remains usable.
            BillingDiagnostics.event("PlayObserver", "assist_overlay_unavailable")
        }
    }

    private fun hideAssistant() {
        val button = assistButton ?: return
        assistButton = null
        runCatching { windows.removeViewImmediate(button) }
    }

    override fun onInterrupt() = hideAssistant()

    override fun onDestroy() {
        hideAssistant()
        BillingDiagnostics.event("PlayObserver", "destroyed")
        super.onDestroy()
    }

    private companion object {
        const val PLAY_PACKAGE = "com.android.vending"
        const val GOOGLE_ONE_PACKAGE = "com.google.android.apps.subscriptions.red"
    }
}
