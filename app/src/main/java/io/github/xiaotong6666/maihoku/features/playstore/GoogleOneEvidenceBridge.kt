package io.github.xiaotong6666.maihoku.features.playstore

import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Binder
import android.os.IBinder
import android.os.Parcel
import android.os.Process
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Module-owned read-only bridge for the Xposed-loaded Google One process. */
class GoogleOneEvidenceService : Service() {
    private val bridge = object : Binder() {
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            if (code != GoogleOneEvidenceProtocol.TRANSACTION_PLAY_CACHE) {
                return super.onTransact(code, data, reply, flags)
            }
            requireGoogleOneOrModuleUid()
            val inspection = PlayLibraryClient.inspectStructured(this@GoogleOneEvidenceService)
            reply?.writeNoException()
            reply?.writeString(inspection.status)
            reply?.writeString(inspection.reason.take(160))
            reply?.writeStringList(inspection.rows.take(PlayLibraryProtocol.LIMIT))
            return true
        }
    }

    override fun onBind(intent: Intent?): IBinder = bridge

    private fun requireGoogleOneOrModuleUid() {
        val caller = Binder.getCallingUid()
        if (caller == Process.myUid()) return
        val packages = packageManager.getPackagesForUid(caller).orEmpty()
        if (GoogleOneEvidenceProtocol.GOOGLE_ONE_PACKAGE !in packages) {
            throw SecurityException("Only Google One may request module-owned evidence")
        }
    }
}

internal object GoogleOneEvidenceProtocol {
    const val MODULE_PACKAGE = "io.github.xiaotong6666.maihoku"
    const val SERVICE_CLASS = "$MODULE_PACKAGE.features.playstore.GoogleOneEvidenceService"
    const val GOOGLE_ONE_PACKAGE = "com.google.android.apps.subscriptions.red"
    const val TRANSACTION_PLAY_CACHE = IBinder.FIRST_CALL_TRANSACTION
}

internal object GoogleOneEvidenceClient {
    fun inspectPlayCache(context: Context): PlayLibraryClient.Inspection {
        val ready = CountDownLatch(1)
        var remote: IBinder? = null
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
                remote = service
                ready.countDown()
            }

            override fun onServiceDisconnected(name: ComponentName?) = Unit
            override fun onNullBinding(name: ComponentName?) = ready.countDown()
        }
        var bound = false
        return try {
            val intent = Intent().setComponent(
                ComponentName(
                    GoogleOneEvidenceProtocol.MODULE_PACKAGE,
                    GoogleOneEvidenceProtocol.SERVICE_CLASS,
                ),
            )
            bound = context.bindService(intent, connection, Context.BIND_AUTO_CREATE)
            if (!bound || !ready.await(2500, TimeUnit.MILLISECONDS) || remote == null) {
                return PlayLibraryClient.Inspection(
                    PlayLibraryProtocol.UNAVAILABLE,
                    emptyList(),
                    "HOST_BRIDGE_BLOCKED",
                )
            }
            val data = Parcel.obtain()
            val reply = Parcel.obtain()
            try {
                if (!remote!!.transact(GoogleOneEvidenceProtocol.TRANSACTION_PLAY_CACHE, data, reply, 0)) {
                    return PlayLibraryClient.Inspection(
                        PlayLibraryProtocol.UNAVAILABLE,
                        emptyList(),
                        "MaiHoku evidence transaction rejected",
                    )
                }
                reply.readException()
                val status = reply.readString() ?: PlayLibraryProtocol.UNAVAILABLE
                val reason = reply.readString().orEmpty()
                val rows = arrayListOf<String>()
                reply.readStringList(rows)
                PlayLibraryClient.Inspection(
                    status,
                    rows,
                    reason,
                )
            } finally {
                data.recycle()
                reply.recycle()
            }
        } catch (error: Exception) {
            PlayLibraryClient.Inspection(
                PlayLibraryProtocol.FAILED,
                emptyList(),
                "HOST_BRIDGE_FAILED:" + error.javaClass.simpleName,
            )
        } finally {
            if (bound) runCatching { context.unbindService(connection) }
        }
    }
}
