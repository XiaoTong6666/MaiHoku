package io.github.xiaotong6666.maihoku.features.playstore

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import android.os.SystemClock
import io.github.xiaotong6666.maihoku.MaiHokuLog
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** Play database diagnostics IPC client. */
internal object PlayLibraryClient {
    data class Inspection(
        val status: String,
        val rows: List<String>,
        val reason: String,
    ) {
        val available: Boolean get() = status == PlayLibraryProtocol.OK
    }

    fun inspect(context: Context): String = render(inspectStructured(context))

    fun inspectStructured(context: Context): Inspection {
        val started = SystemClock.elapsedRealtime()
        MaiHokuLog.i("PlayLibraryIPC", "inspect_start api=" + android.os.Build.VERSION.SDK_INT)
        val connected = AtomicBoolean(false)
        val ready = CountDownLatch(1)
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
                connected.set(true)
                ready.countDown()
            }

            override fun onServiceDisconnected(name: ComponentName?) = Unit

            override fun onNullBinding(name: ComponentName?) {
                ready.countDown()
            }
        }
        var bound = false
        try {
            // An Android 14 cached Play process may buffer ContentObserver's oneway
            // Binder callback. A short-lived standard binding raises its importance
            // while we inspect; no Billing method or purchase API is called here.
            val intent = Intent("com.android.vending.billing.InAppBillingService.BIND")
                .setPackage(PlayLibraryProtocol.PLAY_PACKAGE)
            bound = runCatching { context.bindService(intent, connection, Context.BIND_AUTO_CREATE) }
                .onFailure { MaiHokuLog.w("PlayLibraryIPC", "binding_failed type=" + it.javaClass.simpleName) }
                .getOrDefault(false)
            if (bound) ready.await(1500, TimeUnit.MILLISECONDS)
            MaiHokuLog.i("PlayLibraryIPC", "play_binding bound=$bound connected=" + connected.get())
            val resolver = context.contentResolver
            var current = resolver.call(PlayLibraryProtocol.uri, PlayLibraryProtocol.BEGIN, null, null)
                ?: return Inspection(PlayLibraryProtocol.UNAVAILABLE, emptyList(), "Play IPC provider unavailable")
            var retries = 0
            while (true) {
                val attemptStarted = SystemClock.elapsedRealtime()
                while (current.getString(PlayLibraryProtocol.STATUS) == PlayLibraryProtocol.PENDING &&
                    SystemClock.elapsedRealtime() - attemptStarted < PlayLibraryProtocol.TIMEOUT_MS + 750
                ) {
                    SystemClock.sleep(250)
                    current = resolver.call(PlayLibraryProtocol.uri, PlayLibraryProtocol.PEEK, null, null)
                        ?: return Inspection(PlayLibraryProtocol.UNAVAILABLE, emptyList(), "Play IPC provider disconnected")
                }
                // PEEK converts an expired PENDING request to TIMED_OUT.
                if (current.getString(PlayLibraryProtocol.STATUS) == PlayLibraryProtocol.PENDING) {
                    current = resolver.call(PlayLibraryProtocol.uri, PlayLibraryProtocol.PEEK, null, null)
                        ?: return Inspection(PlayLibraryProtocol.UNAVAILABLE, emptyList(), "Play IPC provider disconnected")
                }
                if (retries != 0 || current.getString(PlayLibraryProtocol.STATUS) !=
                    PlayLibraryProtocol.TIMED_OUT
                ) {
                    break
                }
                // A frozen/cached Play process can deliver the old observer callback
                // after the nonce has expired. BEGIN creates a fresh nonce; late replies
                // to the previous request still fail the provider's nonce check.
                retries++
                MaiHokuLog.i("PlayLibraryIPC", "retry reason=timeout attempt=2")
                current = resolver.call(PlayLibraryProtocol.uri, PlayLibraryProtocol.BEGIN, null, null)
                    ?: return Inspection(PlayLibraryProtocol.UNAVAILABLE, emptyList(), "Play IPC provider disconnected")
            }
            val status = current.getString(PlayLibraryProtocol.STATUS) ?: PlayLibraryProtocol.UNAVAILABLE
            val lines = current.getStringArrayList(PlayLibraryProtocol.ROWS).orEmpty()
            val notice = current.getString(PlayLibraryProtocol.REASON).orEmpty()
            MaiHokuLog.i(
                "PlayLibraryIPC",
                "client_finished status=" + status + " count=" + lines.size +
                    " retries=" + retries + " elapsedMs=" + (SystemClock.elapsedRealtime() - started),
            )
            return Inspection(status, lines, notice)
        } catch (error: Exception) {
            MaiHokuLog.w(
                "PlayLibraryIPC",
                "client_failed type=" + error.javaClass.simpleName +
                    " elapsedMs=" + (SystemClock.elapsedRealtime() - started),
            )
            return Inspection(
                PlayLibraryProtocol.FAILED,
                emptyList(),
                "Play IPC query failed (" + error.javaClass.simpleName + ")",
            )
        } finally {
            if (bound) runCatching { context.unbindService(connection) }
        }
    }

    private fun render(inspection: Inspection): String = when (inspection.status) {
        PlayLibraryProtocol.OK -> {
            if (inspection.rows.isEmpty()) {
                "Play's native database query returned no matching cached subscriptions. " +
                    "That does not mean you have no active subscription."
            } else {
                "Play internal database (native Android SQLite, no root):\n" +
                    inspection.reason + "\n" +
                    inspection.rows.joinToString("\n") +
                    "\n\nPlay cache is not the server's account or refund status. " +
                    "Account groups are anonymized and cannot identify the currently selected Play account."
            }
        }

        PlayLibraryProtocol.SCHEMA_CHANGED -> "Play cache schema changed; no data was read."

        PlayLibraryProtocol.FAILED -> "Play-local query unavailable: " + inspection.reason

        else ->
            "Play did not answer either read-only request. Its process may be cached or frozen; " +
                "open Play Store and retry. If this persists, verify the MaiHoku Play scope in LSPosed. " +
                "No root was attempted."
    }
}
