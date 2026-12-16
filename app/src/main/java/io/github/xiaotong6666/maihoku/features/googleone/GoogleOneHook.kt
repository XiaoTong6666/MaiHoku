package io.github.xiaotong6666.maihoku.features.googleone

import android.app.Activity
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import io.github.xiaotong6666.maihoku.R
import io.github.xiaotong6666.maihoku.features.billing.BillingDiagnostics
import io.github.xiaotong6666.maihoku.features.googleone.account.GoogleOneAccountHint
import io.github.xiaotong6666.maihoku.features.googleone.billing.HostBillingAdapter
import io.github.xiaotong6666.maihoku.hook.BaseHook
import io.github.xiaotong6666.maihoku.hook.HookRuntime
import io.github.xiaotong6666.maihoku.hook.ModuleResources
import java.util.WeakHashMap
import io.github.xiaotong6666.maihoku.MaiHokuLog as Log

/** Adds the offer button within Google One. */
object GoogleOneHook : BaseHook() {
    override val name = "GoogleOneHook"

    private const val TAG = "GoogleOne"
    private const val BUTTON_TAG = "maihoku.googleone.offer.button"
    private val sessions = WeakHashMap<Activity, GoogleOneBillingSession>()

    override fun init(runtime: HookRuntime) {
        val trace = HostBillingAdapter.installObserver(runtime)
        BillingDiagnostics.event(
            "GoogleOne",
            "host_billing_trace_state",
            "found=${trace.found} installed=${trace.installed} total=${trace.total} " +
                "listenerConstructors=${trace.listenerConstructorsInstalled}/${trace.listenerConstructorsFound} " +
                "listenerImplementations=${trace.listenerImplementationsInstalled}/${trace.listenerImplementationsFound} " +
                "hostPurchase=${trace.purchase} hostBilling=unmodified",
        )
        HostBillingAdapter.describeObserved().forEach { shape ->
            BillingDiagnostics.event("GoogleOne", "host_billing_method", shape)
        }
        runtime.hooks.method(
            Activity::class.java.getDeclaredMethod("onResume"),
            "googleone.activity.resume",
        ) {
            after {
                val activity = thisObject as? Activity ?: return@after
                activity.runOnUiThread {
                    GoogleOneVisibleEvidence.record(
                        activity.applicationContext,
                        GoogleOneVisibleEvidence.collect(activity),
                    )
                    installButton(activity)
                    sessions[activity]?.onHostResumed()
                }
            }
        }
        runtime.hooks.method(
            Activity::class.java.getDeclaredMethod("onPause"),
            "googleone.activity.pause",
        ) {
            after {
                val activity = thisObject as? Activity ?: return@after
                sessions[activity]?.onHostPaused()
            }
        }
        runtime.hooks.method(
            Activity::class.java.getDeclaredMethod("onDestroy"),
            "googleone.activity.destroy",
        ) {
            before {
                val activity = thisObject as? Activity ?: return@before
                sessions.remove(activity)?.close()
            }
        }
        try {
            GoogleOneAccountHint.install(runtime)
        } catch (error: Throwable) {
            // The offer inspector stays usable without it; the Play Store then picks the account itself.
            Log.e(TAG, "Failed to install the account hint hook", error)
        }
        Log.i(TAG, "Google One offer inspector hooks installed")
    }

    private fun installButton(activity: Activity) {
        if (activity.isFinishing || activity.isDestroyed) return
        val decor = activity.window?.decorView as? FrameLayout ?: return
        if (decor.findViewWithTag<View>(BUTTON_TAG) != null) return

        val density = activity.resources.displayMetrics.density
        fun dp(value: Int) = (value * density + 0.5f).toInt()
        val button = TextView(activity).apply {
            tag = BUTTON_TAG
            text = ModuleResources.text(activity, R.string.googleone_query_button)
            contentDescription = ModuleResources.text(activity, R.string.googleone_query_button_description)
            setTextColor(Color.WHITE)
            textSize = 13f
            gravity = Gravity.CENTER
            setPadding(dp(14), dp(9), dp(14), dp(9))
            elevation = dp(6).toFloat()
            background = GradientDrawable().apply {
                setColor(Color.rgb(41, 92, 179))
                cornerRadius = dp(28).toFloat()
            }
            setOnClickListener {
                if (activity.isFinishing || activity.isDestroyed) return@setOnClickListener
                BillingDiagnostics.event("GoogleOne", "menu_open")
                val session = sessions.getOrPut(activity) { GoogleOneBillingSession(activity) }
                session.showMenu()
            }
        }
        val layout = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.END or Gravity.BOTTOM,
        ).apply {
            marginEnd = dp(18)
            bottomMargin = dp(88)
        }
        decor.addView(button, layout)
        BillingDiagnostics.event("GoogleOne", "button_installed", "activity=" + activity.javaClass.simpleName)
    }
}
