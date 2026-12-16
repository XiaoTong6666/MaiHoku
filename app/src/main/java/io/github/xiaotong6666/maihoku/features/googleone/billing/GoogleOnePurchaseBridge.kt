package io.github.xiaotong6666.maihoku.features.googleone.billing

import com.android.billingclient.api.Purchase
import org.json.JSONObject
import java.lang.reflect.Field
import java.lang.reflect.Method

/**
 * Read-only boundary for Purchase objects defined by different ClassLoaders.
 * A matching class name cannot make a host Purchase assignable to the module type.
 */
internal object GoogleOnePurchaseBridge {
    enum class Compatibility { SAME_CLASS, READABLE_OTHER_CLASS, CLASS_NOT_FOUND, UNSUPPORTED_API }

    data class Snapshot(
        val packageName: String,
        val products: List<String>,
        val purchaseTime: Long,
        val purchaseState: Int,
        val acknowledged: Boolean,
        val autoRenewing: Boolean,
    )

    private data class Accessors(
        val packageName: Method,
        val products: Method,
        val purchaseTime: Method,
        val purchaseState: Method,
        val acknowledged: Method,
        val autoRenewing: Method,
    )

    private sealed interface Reader {
        data class Methods(val accessors: Accessors) : Reader
        data class JsonField(val field: Field) : Reader
    }

    fun compatibility(loader: ClassLoader): Compatibility {
        val type = try {
            loader.loadClass(Purchase::class.java.name)
        } catch (_: ClassNotFoundException) {
            return Compatibility.CLASS_NOT_FOUND
        }
        if (type === Purchase::class.java) return Compatibility.SAME_CLASS
        return if (reader(type) != null) Compatibility.READABLE_OTHER_CLASS else Compatibility.UNSUPPORTED_API
    }

    fun read(purchase: Any): Snapshot? {
        if (purchase.javaClass.name != Purchase::class.java.name) return null
        val reader = reader(purchase.javaClass) ?: return null
        return try {
            when (reader) {
                is Reader.Methods -> {
                    val getters = reader.accessors
                    val products = getters.products.invoke(purchase) as? List<*> ?: return null
                    Snapshot(
                        packageName = getters.packageName.invoke(purchase) as? String ?: return null,
                        products = products.map { it as? String ?: return null },
                        purchaseTime = getters.purchaseTime.invoke(purchase) as? Long ?: return null,
                        purchaseState = getters.purchaseState.invoke(purchase) as? Int ?: return null,
                        acknowledged = getters.acknowledged.invoke(purchase) as? Boolean ?: return null,
                        autoRenewing = getters.autoRenewing.invoke(purchase) as? Boolean ?: return null,
                    )
                }

                is Reader.JsonField -> readJson(reader.field.get(purchase) as? JSONObject ?: return null)
            }
        } catch (_: ReflectiveOperationException) {
            null
        }
    }

    /** Google One's bundled Purchase is obfuscated, but retains the Play purchase JSON. */
    private fun reader(type: Class<*>): Reader? {
        accessors(type)?.let { return Reader.Methods(it) }
        val field = type.fields.singleOrNull { it.type == JSONObject::class.java } ?: return null
        return Reader.JsonField(field)
    }

    internal fun readJson(json: JSONObject): Snapshot? {
        val packageName = json.optString("packageName")
        val ids = json.optJSONArray("productIds")
        val products = if (ids != null) {
            (0 until ids.length()).map { ids.optString(it) }
        } else {
            listOf(json.optString("productId"))
        }
        if (packageName.isBlank() || products.isEmpty() || products.any(String::isBlank) ||
            !json.has("purchaseTime") || json.isNull("purchaseTime") ||
            !json.has("purchaseState") || json.isNull("purchaseState") ||
            !json.has("acknowledged") || json.isNull("acknowledged") ||
            !json.has("autoRenewing") || json.isNull("autoRenewing")
        ) {
            return null
        }
        val purchaseState = when (json.optInt("purchaseState", -1)) {
            0 -> Purchase.PurchaseState.PURCHASED
            4 -> Purchase.PurchaseState.PENDING
            else -> return null
        }
        return Snapshot(
            packageName,
            products,
            json.optLong("purchaseTime"),
            purchaseState,
            json.optBoolean("acknowledged"),
            json.optBoolean("autoRenewing"),
        )
    }

    private fun accessors(type: Class<*>): Accessors? {
        return try {
            fun getter(name: String, result: Class<*>): Method = type.getMethod(name).also {
                require(it.returnType == result) { "Incompatible Purchase API: $name" }
            }
            val products = type.getMethod("getProducts")
            if (!List::class.java.isAssignableFrom(products.returnType)) return null
            Accessors(
                getter("getPackageName", String::class.java),
                products,
                getter("getPurchaseTime", Long::class.javaPrimitiveType!!),
                getter("getPurchaseState", Int::class.javaPrimitiveType!!),
                getter("isAcknowledged", Boolean::class.javaPrimitiveType!!),
                getter("isAutoRenewing", Boolean::class.javaPrimitiveType!!),
            )
        } catch (_: NoSuchMethodException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }
    }
}
