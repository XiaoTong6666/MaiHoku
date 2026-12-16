package io.github.xiaotong6666.maihoku.features.playstore

import java.time.Instant

/** Pure conversion from Play's private cache fields into a strictly bounded public SKU summary. */
internal object PlayLibraryRecord {
    private const val GOOGLE_ONE_PREFIX = "subs:com.google.android.apps.subscriptions.red:"
    private val skuPattern = Regex("g1\\.[A-Za-z0-9._-]{1,128}")
    private val safeProductId = Regex("[A-Za-z0-9._-]{1,128}")

    fun safeLine(docId: String, renewing: Boolean, expiryMs: Long, accountGroup: Int? = null): String? {
        if (!docId.startsWith(GOOGLE_ONE_PREFIX)) return null
        val suffix = docId.removePrefix(GOOGLE_ONE_PREFIX)
        val sku = skuPattern.find(suffix)?.value?.takeIf {
            it.length <= 128 && it.matches(Regex("[A-Za-z0-9._-]+"))
        } ?: "unknown"
        return safeProductLine(sku, renewing, expiryMs, accountGroup)
    }

    fun safeProductLine(productId: String, renewing: Boolean, expiryMs: Long, accountGroup: Int? = null): String? {
        val sku = productId.takeIf {
            safeProductId.matches(it) && it.startsWith("g1.")
        } ?: return null
        val expiry = if (expiryMs in 1L..253402300799999L) {
            Instant.ofEpochMilli(expiryMs).toString()
        } else {
            "unknown"
        }
        val group = accountGroup?.let { " | cacheAccountGroup=$it" } ?: " | cacheAccount=unknown"
        return "GoogleOne | $sku | autoRenew=$renewing | cachedExpiry=$expiry$group"
    }
}
