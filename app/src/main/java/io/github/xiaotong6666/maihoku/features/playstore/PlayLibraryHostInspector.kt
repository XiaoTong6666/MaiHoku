package io.github.xiaotong6666.maihoku.features.playstore

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import io.github.xiaotong6666.maihoku.MaiHokuLog
import org.json.JSONObject

/**
 * Executes inside com.android.vending under its ordinary UID, with its own
 * database permissions. No root, copying, shell, or direct DB access by MaiHoku.
 */
internal object PlayLibraryHostInspector {
    internal data class Result(val status: String, val lines: ArrayList<String>, val reason: String = "")

    fun inspect(playContext: Context): Result {
        val file = playContext.getDatabasePath("library.db")
        if (!file.isFile) {
            MaiHokuLog.i("PlayLibraryHost", "database_missing")
            return Result(PlayLibraryProtocol.FAILED, arrayListOf(), "Play library cache unavailable")
        }
        return try {
            SQLiteDatabase.openDatabase(
                file.absolutePath,
                null,
                SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS,
            ).use { database ->
                val columnNames = mutableSetOf<String>()
                database.rawQuery("PRAGMA table_info(ownership)", null).use { cursor ->
                    while (cursor.moveToNext()) columnNames.add(cursor.getString(1))
                }
                if (!columnNames.containsAll(
                        setOf("doc_id", "subs_auto_renewing", "subs_valid_until_time", "inapp_purchase_data"),
                    )
                ) {
                    MaiHokuLog.w("PlayLibraryHost", "schema_incompatible ownership=true requiredColumns=false")
                    return Result(
                        PlayLibraryProtocol.SCHEMA_CHANGED,
                        arrayListOf(),
                        "Play ownership schema changed; no unverified fields were queried",
                    )
                }
                data class CachedRow(val productId: String, val renew: Boolean, val expires: Long, val group: Int?)
                val accountGroups = linkedMapOf<String, Int>()
                val cached = arrayListOf<CachedRow>()
                val accountColumn = if ("account" in columnNames) ", account" else ", NULL"
                MaiHokuLog.i(
                    "PlayLibraryHost",
                    "schema_verified ownership=true accountColumn=" +
                        ("account" in columnNames) + " requiredColumns=true",
                )
                val lines = arrayListOf<String>()
                database.rawQuery(
                    "SELECT doc_id, subs_auto_renewing, subs_valid_until_time, inapp_purchase_data$accountColumn " +
                        "FROM ownership WHERE doc_id LIKE ? LIMIT ?",
                    arrayOf(
                        "subs:%",
                        (PlayLibraryProtocol.LIMIT * 4).toString(),
                    ),
                ).use { cursor ->
                    while (cursor.moveToNext()) {
                        val purchase = runCatching {
                            JSONObject(if (cursor.isNull(3)) "{}" else cursor.getString(3).orEmpty())
                        }.getOrNull() ?: continue
                        val packageName = purchase.optString("packageName")
                        val productId = purchase.optString("productId")
                        if (packageName != GOOGLE_ONE_PACKAGE && !productId.startsWith("g1.")) continue
                        if (!PlayLibraryProtocol.safeProductId.matches(productId)) continue
                        val renew = !cursor.isNull(1) && cursor.getInt(1) == 1
                        val expires = if (cursor.isNull(2)) 0L else cursor.getLong(2)
                        val account = if (cursor.isNull(4)) null else cursor.getString(4)?.trim()?.lowercase()
                        val group = account?.takeIf(String::isNotBlank)?.let {
                            accountGroups.getOrPut(it) { accountGroups.size + 1 }
                        }
                        cached += CachedRow(productId, renew, expires, group)
                    }
                }
                val notice = if (accountGroups.size > 1) {
                    "Multiple cache account groups observed; none is verified as active."
                } else {
                    "Active Play account unverified; cache observations only."
                }
                for (row in cached) {
                    PlayLibraryRecord.safeProductLine(row.productId, row.renew, row.expires, row.group)
                        ?.let(lines::add)
                }
                MaiHokuLog.i(
                    "PlayLibraryHost",
                    "query_ok count=" + lines.size +
                        " anonymousGroups=" + accountGroups.size,
                )
                Result(PlayLibraryProtocol.OK, lines, notice)
            }
        } catch (error: Exception) {
            MaiHokuLog.w("PlayLibraryHost", "query_failed type=" + error.javaClass.simpleName)
            Result(PlayLibraryProtocol.FAILED, arrayListOf(), "Native Play SQLite query failed: " + error.javaClass.simpleName)
        }
    }

    private const val GOOGLE_ONE_PACKAGE = "com.google.android.apps.subscriptions.red"
}
