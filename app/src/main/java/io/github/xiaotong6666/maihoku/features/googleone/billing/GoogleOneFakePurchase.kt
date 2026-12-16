package io.github.xiaotong6666.maihoku.features.googleone.billing

import com.android.billingclient.api.Purchase
import org.json.JSONObject

/** Local Billing test fixture. Never returned by BillingClient or used for entitlements. */
internal object GoogleOneFakePurchase {
    data class Payload(val json: String, val signature: String)

    enum class ClassCompatibility {
        SAME_CLASS,
        DIFFERENT_CLASS,
        CLASS_NOT_FOUND,
    }

    /** Keep the fixture independent of the Purchase class and its defining ClassLoader. */
    fun payload(purchaseTimeMillis: Long = System.currentTimeMillis()): Payload {
        val data = JSONObject()
            .put("orderId", "GPA.0000-0000-0000-00000")
            .put("packageName", "com.google.android.apps.subscriptions.red")
            .put("productId", "g1.30tb")
            .put("purchaseTime", purchaseTimeMillis)
            .put("purchaseState", 0)
            .put("purchaseToken", "fake-ultra-token")
            .put("acknowledged", true)
            .put("autoRenewing", true)
        return Payload(data.toString(), "fake-signature")
    }

    /** Constructs only the module's Purchase type for local tests. */
    fun create(): Purchase = payload().let { Purchase(it.json, it.signature) }

    /** A matching binary name does not imply assignability across ClassLoaders. */
    fun classCompatibility(loader: ClassLoader): ClassCompatibility {
        val localClass = Purchase::class.java
        val targetClass = try {
            loader.loadClass(localClass.name)
        } catch (_: ClassNotFoundException) {
            return ClassCompatibility.CLASS_NOT_FOUND
        }
        return if (targetClass === localClass) {
            ClassCompatibility.SAME_CLASS
        } else {
            ClassCompatibility.DIFFERENT_CLASS
        }
    }
}
