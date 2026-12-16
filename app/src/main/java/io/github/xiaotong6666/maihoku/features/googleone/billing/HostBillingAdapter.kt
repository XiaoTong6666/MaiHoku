package io.github.xiaotong6666.maihoku.features.googleone.billing

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.IBinder
import android.os.Looper
import io.github.xiaotong6666.maihoku.features.billing.BillingDiagnostics
import io.github.xiaotong6666.maihoku.hook.HookRuntime
import org.luckypray.dexkit.DexKitBridge
import org.luckypray.dexkit.query.FindClass
import org.luckypray.dexkit.query.FindMethod
import org.luckypray.dexkit.query.matchers.ClassMatcher
import org.luckypray.dexkit.query.matchers.MethodMatcher
import org.luckypray.dexkit.result.MethodData
import java.lang.Void.TYPE
import java.lang.reflect.Constructor
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.util.concurrent.ConcurrentHashMap
import io.github.xiaotong6666.maihoku.MaiHokuLog as Log

/** Host Billing boundary. Resolve obfuscated host symbols only from stable DexKit fingerprints. */
internal object HostBillingAdapter {
    private const val TAG = "GoogleOne"
    private const val PURCHASE_CLASS = "com.android.billingclient.api.Purchase"
    private const val STRING_CLASS = "java.lang.String"
    private val observed = ConcurrentHashMap<Signal, Method>()
    private val hookedListenerClasses = ConcurrentHashMap.newKeySet<Class<*>>()

    internal enum class Signal(val fingerprint: String) {
        SERVICE_BIND("com.android.vending.billing.InAppBillingService.BIND"),
        SERVICE_CONNECTED("com.android.vending.billing.IInAppBillingService"),
        QUERY_DETAILS("getSkuDetails() failed for queryProductDetailsAsync. Response code: "),
        PURCHASE_RESULT("INAPP_PURCHASE_DATA_LIST"),
    }

    data class Status(
        val found: Int,
        val installed: Int,
        val total: Int,
        val purchase: GoogleOnePurchaseBridge.Compatibility,
        val listenerConstructorsFound: Int,
        val listenerConstructorsInstalled: Int,
        val listenerImplementationsFound: Int,
        val listenerImplementationsInstalled: Int,
    )

    private data class InstallCount(val found: Int = 0, val installed: Int = 0)

    internal data class ListenerBinding(
        val constructor: Constructor<*>,
        val argumentIndex: Int,
        val callback: Method,
    )

    /** Only read Purchase instances actually defined by the host ClassLoader. */
    fun readPurchase(loader: ClassLoader, purchase: Any): GoogleOnePurchaseBridge.Snapshot? {
        val type = runCatching {
            Class.forName("com.android.billingclient.api.Purchase", false, loader)
        }.getOrNull() ?: return null
        if (type.classLoader !== loader || !type.isInstance(purchase)) return null
        return GoogleOnePurchaseBridge.read(purchase)
    }

    fun installObserver(runtime: HookRuntime): Status {
        var found = 0
        var installed = 0
        var billingClient: Class<*>? = null
        var purchaseResult: MethodData? = null
        var contract: Method? = null
        var listenerImplementations = InstallCount()
        runCatching {
            runtime.dexKit.useBridge { bridge ->
                for (signal in Signal.entries) {
                    val candidates = bridge.findMethod(
                        FindMethod.create().matcher(
                            MethodMatcher.create().apply { usingStrings(signal.fingerprint) },
                        ),
                    )
                    val methods = candidates.mapNotNull { data ->
                        val method = runCatching {
                            data.getMethodInstance(runtime.classLoader)
                        }.getOrNull() ?: return@mapNotNull null
                        if (method.declaringClass.classLoader !== runtime.classLoader ||
                            !matches(signal, method)
                        ) {
                            return@mapNotNull null
                        }
                        data to method
                    }.distinctBy { it.second }
                    if (methods.size != 1) {
                        Log.w(
                            TAG,
                            "Host Billing ${signal.name}: ${candidates.size} fingerprints, " +
                                "${methods.size} verified methods",
                        )
                        continue
                    }
                    found++
                    val (data, method) = methods.single()
                    observed[signal] = method
                    if (signal == Signal.SERVICE_BIND) billingClient = method.declaringClass
                    if (signal == Signal.PURCHASE_RESULT) purchaseResult = data
                    runCatching {
                        runtime.hooks.around(method, "googleone.billing.host.${signal.name.lowercase()}") {
                            Log.i(TAG, "Host Billing ${signal.name} invoked")
                            proceed()
                        }
                    }.onSuccess {
                        installed++
                        Log.i(TAG, "Host Billing ${signal.name} trace installed")
                    }.onFailure { Log.w(TAG, "Unable to trace host Billing ${signal.name}", it) }
                }
                val client = billingClient
                val result = purchaseResult
                if (client != null && result != null) {
                    contract = resolvePurchaseCallback(runtime.classLoader, client, result)
                    contract?.let {
                        listenerImplementations = installListenerImplementations(runtime, bridge, it)
                    }
                }
            }
        }.onFailure { BillingDiagnostics.failure("GoogleOne", "host_billing_dexkit", it) }
        val client = billingClient
        val callback = contract
        val bindings = if (client != null && callback != null) {
            listenerBindings(client, callback)
        } else {
            emptyList()
        }
        var listenerConstructorsInstalled = 0
        bindings.forEachIndexed { index, binding ->
            runCatching {
                runtime.hooks.method(binding.constructor, "googleone.billing.host.listener.$index") {
                    before {
                        val listener = arg(binding.argumentIndex) ?: return@before
                        installListenerCallback(runtime, listener, binding.callback)
                    }
                }
            }.onSuccess {
                listenerConstructorsInstalled++
            }.onFailure { Log.w(TAG, "Unable to observe host Billing listener constructor", it) }
        }
        return Status(
            found,
            installed,
            Signal.entries.size,
            GoogleOnePurchaseBridge.compatibility(runtime.classLoader),
            bindings.size,
            listenerConstructorsInstalled,
            listenerImplementations.found,
            listenerImplementations.installed,
        )
    }

    /**
     * Require the listener to be called directly by the purchase-result parser and passed
     * into the DexKit-resolved Billing client. This avoids guessing from a generic signature.
     */
    private fun resolvePurchaseCallback(
        loader: ClassLoader,
        client: Class<*>,
        purchaseResult: MethodData,
    ): Method? {
        val purchaseFactories = purchaseResult.invokes.filter(::createsPurchase)
        if (purchaseFactories.isEmpty()) {
            Log.w(TAG, "Host Billing purchase-result method does not create Purchase")
            return null
        }
        val constructorTypes = client.declaredConstructors
            .flatMap { it.parameterTypes.asList() }
            .toSet()
        val callbacks = purchaseResult.invokes.mapNotNull { data ->
            val method = runCatching { data.getMethodInstance(loader) }.getOrNull()
                ?: return@mapNotNull null
            method.takeIf {
                it.declaringClass.classLoader === loader &&
                    it.declaringClass.isInterface &&
                    it.declaringClass in constructorTypes &&
                    isPurchaseCallbackShape(it)
            }
        }.distinct()
        if (callbacks.size != 1) {
            Log.w(TAG, "Host Billing purchase listener: ${callbacks.size} verified callbacks")
            return null
        }
        val callback = callbacks.single()
        BillingDiagnostics.event(
            "GoogleOne",
            "host_listener_contract",
            "factory=" + purchaseFactories.joinToString { "${it.declaredClassName}.${it.name}" } +
                " callback=${callback.declaringClass.name}.${callback.name}",
        )
        return callback
    }

    /** Billing may construct Purchase directly or delegate parsing to a helper returning it. */
    private fun createsPurchase(method: MethodData): Boolean {
        if (method.isConstructor) {
            return method.declaredClassName == PURCHASE_CLASS &&
                method.paramTypeNames == listOf(STRING_CLASS, STRING_CLASS)
        }
        return method.returnTypeName == PURCHASE_CLASS &&
            method.paramTypeNames.size >= 2 &&
            method.paramTypeNames[0] == STRING_CLASS &&
            method.paramTypeNames[1] == STRING_CLASS
    }

    internal fun listenerBindings(client: Class<*>, callback: Method): List<ListenerBinding> = client.declaredConstructors.flatMap { constructor ->
        constructor.parameterTypes.mapIndexedNotNull { index, type ->
            if (type === callback.declaringClass) {
                ListenerBinding(constructor, index, callback)
            } else {
                null
            }
        }
    }.distinctBy { it.constructor.toGenericString() to it.argumentIndex }

    private fun isPurchaseCallbackShape(method: Method): Boolean = method.returnType == TYPE &&
        method.parameterTypes.size == 2 &&
        !method.parameterTypes[0].isPrimitive &&
        List::class.java.isAssignableFrom(method.parameterTypes[1])

    private fun installListenerImplementations(
        runtime: HookRuntime,
        bridge: DexKitBridge,
        contract: Method,
    ): InstallCount {
        val classes = bridge.findClass(
            FindClass.create().matcher(
                ClassMatcher.create().addInterface(contract.declaringClass.name),
            ),
        ).mapNotNull { data ->
            runCatching { data.getInstance(runtime.classLoader) }.getOrNull()
        }.filter { type ->
            type.classLoader === runtime.classLoader &&
                !type.isInterface && !Modifier.isAbstract(type.modifiers)
        }.distinct()
        BillingDiagnostics.event(
            "GoogleOne",
            "host_listener_types",
            "contract=${contract.declaringClass.name} matches=${classes.size}",
        )
        return InstallCount(
            found = classes.size,
            installed = classes.count { type -> installListenerCallback(runtime, type, contract) },
        )
    }

    private fun installListenerCallback(runtime: HookRuntime, listener: Any, contract: Method) {
        installListenerCallback(runtime, listener.javaClass, contract)
    }

    private fun installListenerCallback(runtime: HookRuntime, type: Class<*>, contract: Method): Boolean {
        synchronized(hookedListenerClasses) {
            if (type in hookedListenerClasses) return false
            val method = type.methods.singleOrNull { candidate ->
                candidate.name == contract.name &&
                    candidate.returnType == TYPE &&
                    candidate.parameterTypes.contentEquals(contract.parameterTypes)
            } ?: run {
                Log.w(TAG, "Unable to resolve host Billing listener callback on ${type.name}")
                return false
            }
            val installed = runCatching {
                runtime.hooks.around(method, "googleone.billing.host.listener.${type.name}") {
                    val purchases = arg(1) as? List<*>
                    val snapshots = purchases.orEmpty().mapNotNull { purchase ->
                        purchase?.let { readPurchase(runtime.classLoader, it) }
                    }
                    BillingDiagnostics.event(
                        "GoogleOne",
                        "host_listener_callback",
                        "listener=${type.name} count=${purchases?.size ?: 0} readable=${snapshots.size} " +
                            "products=${snapshots.flatMap { it.products }.distinct()} " +
                            "states=${snapshots.map { it.purchaseState }} onMain=" +
                            (Looper.myLooper() == Looper.getMainLooper()),
                    )
                    proceed()
                }
            }.onFailure {
                Log.w(TAG, "Unable to hook host Billing listener callback on ${type.name}", it)
            }.isSuccess
            if (!installed) return false
            hookedListenerClasses.add(type)
            BillingDiagnostics.event(
                "GoogleOne",
                "host_listener_hooked",
                "listener=${type.name} callback=${method.name} loaderMatch=${type.classLoader === runtime.classLoader}",
            )
            return true
        }
    }

    /** Runtime shape of methods already resolved from this host APK. */
    fun describeObserved(): List<String> = Signal.entries.mapNotNull { signal ->
        observed[signal]?.let { method ->
            "${signal.name}=${method.declaringClass.name}#${method.name}" +
                method.parameterTypes.joinToString(prefix = "(", postfix = ")") { it.name } +
                ":${method.returnType.name}"
        }
    }

    /** Verify the public Android boundary and method shape, never an R8 method name. */
    internal fun matches(signal: Signal, method: Method): Boolean {
        if (Modifier.isAbstract(method.modifiers) || Modifier.isStatic(method.modifiers)) return false
        val params = method.parameterTypes
        return when (signal) {
            Signal.SERVICE_BIND ->
                method.returnType == TYPE && params.size == 2 &&
                    params[1] == Int::class.javaPrimitiveType

            Signal.SERVICE_CONNECTED ->
                method.name == "onServiceConnected" && method.returnType == TYPE &&
                    params.contentEquals(arrayOf(ComponentName::class.java, IBinder::class.java))

            Signal.QUERY_DETAILS ->
                params.size == 1 && !params[0].isPrimitive &&
                    method.returnType != TYPE && !method.returnType.isPrimitive

            Signal.PURCHASE_RESULT ->
                method.name == "onReceive" && method.returnType == TYPE &&
                    params.contentEquals(arrayOf(Context::class.java, Intent::class.java))
        }
    }
}
