package io.github.xiaotong6666.maihoku.features.playstore

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.os.Process
import android.os.SystemClock
import io.github.xiaotong6666.maihoku.MaiHokuLog
import java.security.SecureRandom

/**
 * Process-private mailbox. Exported only because Google Play runs with a different UID.
 * Every operation checks the Binder caller's UID and package identity.
 *
 * Requests carry a random nonce; only a real Play-UID caller may publish results.
 * Publishes the filtered Play cache records over the provider channel.
 */
class PlayLibraryBridgeProvider : ContentProvider() {
    private val random = SecureRandom()
    private var activeNonce = ""
    private var requestedAt = 0L
    private var lastStatus = PlayLibraryProtocol.UNAVAILABLE
    private var lastReason = ""
    private var rows = arrayListOf<String>()

    override fun onCreate(): Boolean = true

    @Synchronized
    override fun call(method: String, arg: String?, extras: Bundle?): Bundle = when (method) {
        PlayLibraryProtocol.BEGIN -> {
            requireOwnUid()
            val now = SystemClock.elapsedRealtime()
            if (lastStatus != PlayLibraryProtocol.PENDING ||
                now - requestedAt > PlayLibraryProtocol.TIMEOUT_MS
            ) {
                activeNonce = ByteArray(16).also(random::nextBytes).joinToString("") { "%02x".format(it) }
                requestedAt = now
                lastStatus = PlayLibraryProtocol.PENDING
                lastReason = ""
                rows.clear()
                val trigger = PlayLibraryProtocol.uri.buildUpon().appendPath(activeNonce).build()
                context!!.contentResolver.notifyChange(trigger, null)
                MaiHokuLog.i("PlayLibraryIPC", "request_issued")
            }
            statusBundle()
        }

        PlayLibraryProtocol.PEEK -> {
            requireOwnUid()
            if (lastStatus == PlayLibraryProtocol.PENDING &&
                SystemClock.elapsedRealtime() - requestedAt > PlayLibraryProtocol.TIMEOUT_MS
            ) {
                lastStatus = PlayLibraryProtocol.TIMED_OUT
                lastReason = "No Play hook response. Enable Play Store scope and restart Play Store."
            }
            statusBundle()
        }

        PlayLibraryProtocol.CHECK_NONCE -> {
            requirePlayUid()
            val valid = lastStatus == PlayLibraryProtocol.PENDING &&
                extras?.getString(PlayLibraryProtocol.NONCE) == activeNonce &&
                SystemClock.elapsedRealtime() - requestedAt <= PlayLibraryProtocol.TIMEOUT_MS
            Bundle().apply { putBoolean("valid", valid) }
        }

        PlayLibraryProtocol.PUBLISH -> {
            requirePlayUid()
            val nonce = extras?.getString(PlayLibraryProtocol.NONCE).orEmpty()
            if (lastStatus != PlayLibraryProtocol.PENDING || nonce != activeNonce ||
                SystemClock.elapsedRealtime() - requestedAt > PlayLibraryProtocol.TIMEOUT_MS ||
                !PlayLibraryProtocol.noncePattern.matches(nonce)
            ) {
                MaiHokuLog.w("PlayLibraryIPC", "stale_publish_ignored")
                Bundle().apply { putBoolean("accepted", false) }
            } else {
                val status = extras?.getString(PlayLibraryProtocol.STATUS)
                lastStatus = when (status) {
                    PlayLibraryProtocol.OK, PlayLibraryProtocol.SCHEMA_CHANGED, PlayLibraryProtocol.FAILED -> status
                    else -> PlayLibraryProtocol.FAILED
                }
                lastReason = extras?.getString(PlayLibraryProtocol.REASON).orEmpty().take(120)
                val incoming = extras?.getStringArrayList(PlayLibraryProtocol.ROWS).orEmpty()
                rows = ArrayList(
                    incoming.take(PlayLibraryProtocol.LIMIT).filter { row ->
                        row.length <= 230 && row.all { c -> c.code in 32..126 }
                    },
                )
                MaiHokuLog.i("PlayLibraryIPC", "publish_received status=" + lastStatus + " rows=" + rows.size)
                Bundle().apply { putBoolean("accepted", true) }
            }
        }

        else -> throw IllegalArgumentException("Unsupported Play library IPC operation")
    }

    private fun statusBundle() = Bundle().apply {
        putString(PlayLibraryProtocol.STATUS, lastStatus)
        putString(PlayLibraryProtocol.REASON, lastReason)
        putStringArrayList(PlayLibraryProtocol.ROWS, ArrayList(rows))
        putLong(PlayLibraryProtocol.CREATED, requestedAt)
    }

    private fun requireOwnUid() {
        if (Binder.getCallingUid() != Process.myUid()) throw SecurityException("Only MaiHoku may query results")
    }

    private fun requirePlayUid() {
        val caller = Binder.getCallingUid()
        val packages = context?.packageManager?.getPackagesForUid(caller).orEmpty()
        if (caller == Process.myUid() || PlayLibraryProtocol.PLAY_PACKAGE !in packages) {
            throw SecurityException("Only Google Play can publish Play-local diagnostics")
        }
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor? = throw SecurityException("Use authenticated call API")

    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = throw SecurityException("Read-only IPC")
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = throw SecurityException("Read-only IPC")

    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = throw SecurityException("Read-only IPC")
}
