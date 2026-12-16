package io.github.xiaotong6666.maihoku.features.playstore

import android.app.Activity
import android.app.Application
import android.content.Context
import android.database.ContentObserver
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import io.github.xiaotong6666.maihoku.MaiHokuLog
import io.github.xiaotong6666.maihoku.features.billing.BillingDiagnostics
import io.github.xiaotong6666.maihoku.hook.BaseHook
import io.github.xiaotong6666.maihoku.hook.HookRuntime
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/** Hooks Play to serve local database diagnostics. */
object PlayLibraryHostHook : BaseHook() {
    override val name = "PlayLibraryHostHook"
    private val installed = AtomicBoolean(false)
    private val executor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "MaiHoku-PlayLibrary-Read").apply { isDaemon = true }
    }

    override fun init(runtime: HookRuntime) {
        runtime.hooks.method(
            Application::class.java.getDeclaredMethod("attach", Context::class.java),
            "maihoku.playlibrary.app.attach",
        ) {
            after {
                val app = thisObject as? Application ?: return@after
                install(app)
            }
        }
        runtime.hooks.method(
            Activity::class.java.getDeclaredMethod("onResume"),
            "maihoku.playlibrary.activity.resume",
        ) {
            after {
                val activity = thisObject as? Activity ?: return@after
                activity.application?.let(::install)
            }
        }
        BillingDiagnostics.event("PlayLibraryHost", "hooks_installed")
    }

    private fun install(application: Application) {
        if (application.packageName != PlayLibraryProtocol.PLAY_PACKAGE) return
        if (Build.VERSION.SDK_INT >= 28 && Application.getProcessName() != PlayLibraryProtocol.PLAY_PACKAGE) return
        if (!installed.compareAndSet(false, true)) return
        val app = application.applicationContext ?: application
        try {
            // No main-thread Handler: ContentObserver delivers on its Binder callback
            // thread and only queues work. Play's main Looper can be busy on a cold resume.
            val observer = object : ContentObserver(null) {
                override fun onChange(selfChange: Boolean, uri: Uri?) {
                    val nonce = uri?.lastPathSegment ?: return
                    if (!PlayLibraryProtocol.noncePattern.matches(nonce)) return
                    if (!uri.toString().startsWith(PlayLibraryProtocol.uri.toString() + "/")) return
                    BillingDiagnostics.event("PlayLibraryHost", "observer_request", "nonceValid=true")
                    executor.execute { inspectAndPublish(app, nonce) }
                }
            }
            app.contentResolver.registerContentObserver(PlayLibraryProtocol.uri, true, observer)
            BillingDiagnostics.event("PlayLibraryHost", "observer_registered", "process=main")
        } catch (error: Exception) {
            installed.set(false)
            BillingDiagnostics.failure("PlayLibraryHost", "observer_registration", error)
        }
    }

    private fun inspectAndPublish(app: Context, nonce: String) {
        val started = SystemClock.elapsedRealtime()
        try {
            val request = Bundle().apply { putString(PlayLibraryProtocol.NONCE, nonce) }
            val permitted = app.contentResolver.call(
                PlayLibraryProtocol.uri,
                PlayLibraryProtocol.CHECK_NONCE,
                null,
                request,
            )?.getBoolean("valid") == true
            if (!permitted) {
                BillingDiagnostics.event("PlayLibraryHost", "request_rejected", "nonceValid=false")
                return
            }
        } catch (error: Exception) {
            BillingDiagnostics.failure("PlayLibraryHost", "request_auth", error)
            return
        }
        val result = PlayLibraryHostInspector.inspect(app)
        val payload = Bundle().apply {
            putString(PlayLibraryProtocol.NONCE, nonce)
            putString(PlayLibraryProtocol.STATUS, result.status)
            putString(PlayLibraryProtocol.REASON, result.reason)
            putStringArrayList(PlayLibraryProtocol.ROWS, result.lines)
        }
        try {
            val response = app.contentResolver.call(PlayLibraryProtocol.uri, PlayLibraryProtocol.PUBLISH, null, payload)
            BillingDiagnostics.event(
                "PlayLibraryHost",
                "result_published",
                "status=" + result.status + " count=" + result.lines.size +
                    " accepted=" + (response?.getBoolean("accepted") == true) +
                    " elapsedMs=" + (SystemClock.elapsedRealtime() - started),
            )
        } catch (error: Exception) {
            BillingDiagnostics.failure("PlayLibraryHost", "result_publish", error)
        }
    }
}
