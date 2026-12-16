package io.github.xiaotong6666.maihoku.features.playstore

import android.net.Uri

/** Play cache IPC contract. */
internal object PlayLibraryProtocol {
    const val MODULE_PACKAGE = "io.github.xiaotong6666.maihoku"
    const val PLAY_PACKAGE = "com.android.vending"
    const val AUTHORITY = "$MODULE_PACKAGE.playlibrary"
    val uri: Uri = Uri.parse("content://$AUTHORITY/snapshot")

    const val BEGIN = "begin"
    const val PEEK = "peek"
    const val CHECK_NONCE = "check_nonce"
    const val PUBLISH = "publish"
    const val STATUS = "status"
    const val NONCE = "nonce"
    const val ROWS = "rows"
    const val REASON = "reason"
    const val CREATED = "created"
    const val PENDING = "pending"
    const val OK = "ok"
    const val UNAVAILABLE = "unavailable"
    const val TIMED_OUT = "timed_out"
    const val SCHEMA_CHANGED = "schema_changed"
    const val FAILED = "failed"

    const val LIMIT = 40
    const val TIMEOUT_MS = 7_500L
    val noncePattern = Regex("[0-9a-f]{32}")
    val safeProductId = Regex("[A-Za-z0-9._-]{1,128}")
}
