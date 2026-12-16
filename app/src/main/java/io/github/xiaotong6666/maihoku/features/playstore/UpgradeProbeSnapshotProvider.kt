package io.github.xiaotong6666.maihoku.features.playstore

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.os.Process
import android.view.accessibility.AccessibilityManager

/** One-time probe control and attempt-bound checkout observations. */
class UpgradeProbeSnapshotProvider : ContentProvider() {
    override fun onCreate() = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        val caller = Binder.getCallingUid()
        val packages = context!!.packageManager.getPackagesForUid(caller).orEmpty()
        if (caller != Process.myUid() && "com.google.android.apps.subscriptions.red" !in packages) {
            throw SecurityException("Google One scope required")
        }
        val session = UpgradeProbeObservationSession(context!!)
        val id = arg.orEmpty()
        return when (method) {
            "observe" -> {
                val manager = context!!.getSystemService(AccessibilityManager::class.java)
                val enabled = manager.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
                    .any {
                        it.resolveInfo.serviceInfo.name == PlayCheckoutAccessibilityService::class.java.name &&
                            it.resolveInfo.serviceInfo.packageName == context!!.packageName
                    }
                if (enabled) PlayCheckoutSnapshotStore(context!!).setAssistanceEnabled(false)
                Bundle().apply { putBoolean("armed", enabled && session.observe(id)) }
            }

            "disarm" -> {
                session.disarm(id)
                Bundle().apply { putBoolean("ok", true) }
            }

            "peek" -> {
                val result = session.result(id)
                Bundle().apply {
                    putBoolean("found", result != null)
                    if (result != null) {
                        putString("id", result.id)
                        putLong("at", result.at)
                        putString("status", result.status)
                        putString("price", result.price)
                        putInt("days", result.days)
                    }
                }
            }

            else -> throw IllegalArgumentException("Unsupported upgrade probe operation")
        }
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor? = throw SecurityException("Use call()")
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = throw SecurityException("Read-only")
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = throw SecurityException("Read-only")
    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int = throw SecurityException("Read-only")
}
