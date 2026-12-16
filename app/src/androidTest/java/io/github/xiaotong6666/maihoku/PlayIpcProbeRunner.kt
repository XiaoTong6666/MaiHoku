package io.github.xiaotong6666.maihoku

import android.app.Instrumentation
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import com.android.billingclient.api.BillingClient
import com.android.billingclient.api.BillingFlowParams
import com.android.billingclient.api.BillingResult
import com.android.billingclient.api.Purchase
import com.android.billingclient.api.PurchasesResponseListener
import dalvik.system.DexClassLoader
import io.github.xiaotong6666.maihoku.features.billing.PlayBillingCompatibility
import io.github.xiaotong6666.maihoku.features.googleone.UpgradeProbeController
import io.github.xiaotong6666.maihoku.features.googleone.UpgradeProbeJournal
import io.github.xiaotong6666.maihoku.features.googleone.billing.GoogleOneFakePurchase
import io.github.xiaotong6666.maihoku.features.googleone.billing.ManualTrialStageJournal
import io.github.xiaotong6666.maihoku.features.googleone.billing.ManualTrialStageObservation
import io.github.xiaotong6666.maihoku.features.googleone.billing.PlanAPurchaseSourceGate
import io.github.xiaotong6666.maihoku.features.googleone.billing.PlanAStageObservation
import io.github.xiaotong6666.maihoku.features.googleone.query.GoogleOneSkuDiff
import io.github.xiaotong6666.maihoku.features.playstore.ArchivedUpgradeProbe
import io.github.xiaotong6666.maihoku.features.playstore.CheckoutProrationQuote
import io.github.xiaotong6666.maihoku.features.playstore.PlayCheckoutSnapshot
import io.github.xiaotong6666.maihoku.features.playstore.PlayCheckoutSnapshotStore
import io.github.xiaotong6666.maihoku.features.playstore.PlayLibraryClient
import io.github.xiaotong6666.maihoku.features.playstore.PlayLibraryRecord
import io.github.xiaotong6666.maihoku.features.playstore.UpgradeProbeObservationSession
import org.json.JSONObject
import java.lang.reflect.InvocationTargetException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Device smoke test for the archive upgrade-probe journal and read-only snapshot bridge. */
class PlayIpcProbeRunner : Instrumentation() {
    private var readOnly = false
    private var controlledBilling = false

    override fun onCreate(arguments: Bundle?) {
        super.onCreate(arguments)
        readOnly = arguments?.getString("mode") == "fuxi_readonly"
        controlledBilling = arguments?.getString("mode") == "controlled_billing"
        start()
    }

    override fun onStart() {
        super.onStart()
        if (controlledBilling) {
            runControlledBilling()
            return
        }
        if (readOnly) {
            runReadonlyDiagnostics()
            return
        }
        val prefs = targetContext.getSharedPreferences("maihoku_googleone_upgrade_probe", 0)
        val saved = prefs.all.toMap()
        val gatePrefs = targetContext.getSharedPreferences("maihoku_upgrade_probe_observation", 0)
        val gateSaved = gatePrefs.all.toMap()
        val trialPrefs = targetContext.getSharedPreferences("maihoku_googleone_manual_trial", 0)
        val trialSaved = trialPrefs.all.toMap()
        val checkoutPrefs = targetContext.getSharedPreferences("maihoku_play_checkout", 0)
        val checkoutSaved = checkoutPrefs.all.toMap()
        var step = 0
        fun ensure(value: Boolean) {
            step++
            check(value) { "assertion=$step" }
        }
        val report = runCatching {
            try {
                val journal = UpgradeProbeJournal(targetContext)
                journal.reset()
                ensure(journal.candidates.size == 30 && journal.mode == 5)
                ensure(journal.sourceMode == UpgradeProbeJournal.SourceMode.UPGRADE)
                journal.sourceMode = UpgradeProbeJournal.SourceMode.ORDINARY
                ensure(UpgradeProbeJournal(targetContext).sourceMode == UpgradeProbeJournal.SourceMode.ORDINARY)
                journal.sourceMode = UpgradeProbeJournal.SourceMode.UPGRADE
                ensure(journal.candidates.first() == "g1.20tb")
                ensure(UpgradeProbeController.replacementMode(1) == BillingFlowParams.SubscriptionUpdateParams.ReplacementMode.WITH_TIME_PRORATION)
                ensure(UpgradeProbeController.replacementMode(2) == BillingFlowParams.SubscriptionUpdateParams.ReplacementMode.CHARGE_PRORATED_PRICE)
                ensure(UpgradeProbeController.replacementMode(3) == BillingFlowParams.SubscriptionUpdateParams.ReplacementMode.WITHOUT_PRORATION)
                ensure(UpgradeProbeController.replacementMode(4) == BillingFlowParams.SubscriptionUpdateParams.ReplacementMode.DEFERRED)
                ensure(UpgradeProbeController.replacementMode(5) == BillingFlowParams.SubscriptionUpdateParams.ReplacementMode.CHARGE_FULL_PRICE)
                ensure(UpgradeProbeController.replacementMode(4) == 6)
                ensure(BillingFlowParams.SubscriptionUpdateParams.ReplacementMode.DEFERRED != 4)
                ensure(runCatching { UpgradeProbeController.replacementMode(6) }.isFailure)
                journal.mode = 3
                ensure(journal.acceptSource("test-old-token"))
                ensure(!journal.acceptSource("another-token"))
                val first = journal.next!!
                ensure(journal.begin(first))
                val attemptId = journal.pending!!.id
                ensure(attemptId.isNotBlank())
                ensure(!journal.begin(first))
                ensure(journal.markLaunched(first, 123456L))
                ensure(journal.pending?.launchedAt == 123456L)
                ensure(journal.pending?.id == attemptId)
                ensure(journal.finish(first, "NOLAUNCH", 5, "sample debug"))
                ensure(journal.results.single().status == "NOLAUNCH")
                ensure(journal.report().contains("code=5"))
                ensure(journal.next == journal.candidates[1])
                ensure(
                    ArchivedUpgradeProbe.classifyVisibleLabels(listOf("无法变更订阅")) ==
                        ArchivedUpgradeProbe.Status.REFUSED,
                )
                ensure(
                    ArchivedUpgradeProbe.fromSnapshot(
                        PlayCheckoutSnapshot.analyze(
                            listOf(
                                "开始日期：2026年12月6日",
                                "US$9.99/month",
                            ),
                        ),
                    ) == ArchivedUpgradeProbe.Status.PULLED,
                )
                ensure(
                    ArchivedUpgradeProbe.observationStatus(
                        PlayCheckoutSnapshot.analyze(listOf("Google Play")),
                        listOf("Google Play"),
                    ) == null,
                )
                ensure(
                    ArchivedUpgradeProbe.observationStatus(
                        PlayCheckoutSnapshot.analyze(listOf("无法更改")),
                        listOf("无法更改"),
                    ) == null,
                )
                val quoteLabels = listOf("定期購入", "¥1,300 / month")
                ensure(
                    ArchivedUpgradeProbe.observationStatus(
                        PlayCheckoutSnapshot.analyze(quoteLabels),
                        quoteLabels,
                    ) == "PULLED",
                )
                for (labels in listOf(
                    listOf("Start date", "Dec 6, 2026", "US$9.99 / month", "Subscribe"),
                    listOf("開始日：2026年12月6日", "¥1,300 / 月", "定期購入"),
                )) {
                    val quote = PlayCheckoutSnapshot.analyze(labels)
                    ensure(quote.proration?.startDates?.size == 1)
                    ensure(ArchivedUpgradeProbe.classifyVisibleLabels(labels) == ArchivedUpgradeProbe.Status.PULLED)
                    ensure(ArchivedUpgradeProbe.observationStatus(quote, labels) == "PULLED")
                }
                ensure(
                    ArchivedUpgradeProbe.fromSnapshot(
                        PlayCheckoutSnapshot.analyze(
                            listOf("Google Play", "US$9.99 / month"),
                        ),
                    ) == ArchivedUpgradeProbe.Status.SILENT,
                )
                val authLabels = listOf("Verify", "¥1,300")
                ensure(
                    ArchivedUpgradeProbe.observationStatus(
                        PlayCheckoutSnapshot.analyze(authLabels),
                        authLabels,
                    ) == "AUTH_REQUIRED",
                )
                ensure(
                    ArchivedUpgradeProbe.observationStatus(
                        PlayCheckoutSnapshot.analyze(listOf("无法变更订阅")),
                        listOf("无法变更订阅"),
                    ) == "REFUSED",
                )
                val observation = UpgradeProbeObservationSession(targetContext)
                observation.disarm("attempt-a")
                ensure(observation.observe("attempt-a", 1_000_000L))
                ensure(observation.active(1_000_001L)?.id == "attempt-a")
                ensure(observation.active(1_045_001L) == null)
                val checkout = PlayCheckoutSnapshot.analyze(listOf("无法变更订阅"), at = 1_000_003L)
                ensure(!observation.finish("attempt-b", "REFUSED", checkout, now = 1_000_005L))
                ensure(observation.finish("attempt-a", "REFUSED", checkout, now = 1_000_005L))
                ensure(observation.active(1_000_006L) == null)
                ensure(observation.result("attempt-a")?.status == "REFUSED")
                ensure(observation.result("attempt-b") == null)
                ensure(!observation.finish("attempt-a", "REFUSED", checkout, now = 1_000_006L))
                ensure(observation.observe("attempt-b", 1_020_000L))
                ensure(observation.result("attempt-a") == null)
                observation.disarm("attempt-a")
                ensure(observation.active(1_020_001L)?.id == "attempt-b")
                val result = targetContext.contentResolver.call(
                    Uri.parse("content://io.github.xiaotong6666.maihoku.upgradeprobe"),
                    "peek",
                    "attempt-a",
                    null,
                )
                ensure(result != null && !result.getBoolean("found"))
                observation.disarm("attempt-b")
                ensure(observation.active(1_020_001L) == null)
                ensure(observation.observe("manual-attempt", 1_030_000L))
                ensure(observation.active(1_030_001L)?.id == "manual-attempt")
                ensure(observation.finish("manual-attempt", "PULLED", checkout, now = 1_030_004L))
                ensure(observation.result("manual-attempt")?.status == "PULLED")
                ensure(
                    ArchivedUpgradeProbe.fromSnapshot(
                        PlayCheckoutSnapshot.analyze(
                            listOf(
                                "定期購入",
                                "¥1,300 / month",
                            ),
                        ),
                    ) == ArchivedUpgradeProbe.Status.PULLED,
                )
                val trial = ManualTrialStageJournal(targetContext)
                trial.reset()
                ensure(trial.recordPending("trial-a"))
                val trialPending = trial.pending()!!
                ensure(
                    ManualTrialStageObservation.reconcile(
                        trialPending,
                        emptyList(),
                    ) == ManualTrialStageObservation.State.WAITING,
                )
                val trialState = ManualTrialStageObservation.reconcile(
                    trialPending,
                    listOf(
                        ManualTrialStageObservation.Observation(
                            setOf("trial-a"),
                            Purchase.PurchaseState.PURCHASED,
                            true,
                        ),
                    ),
                )
                ensure(trialState == ManualTrialStageObservation.State.EXPECTED_OBSERVED)
                trial.recordObservation(trialState)
                ensure(trial.pending() == null && trial.completed() == listOf("trial-a"))
                val checkoutStore = PlayCheckoutSnapshotStore(targetContext)
                checkoutStore.clear()
                val checkoutSnapshot = PlayCheckoutSnapshot.analyze(
                    listOf(
                        "Account test-user@example.com",
                        "今天应付",
                        "NZ$0.00",
                        "续订 NZ$29.99 / month",
                        "订阅",
                    ),
                )
                ensure(checkoutSnapshot.amount == "0.00" && checkoutSnapshot.currency == "NZ$")
                ensure(checkoutStore.save(checkoutSnapshot))
                val restoredCheckout = checkoutStore.load()!!
                ensure(restoredCheckout.amount == "0.00")
                ensure(restoredCheckout.diagnosticLabels.any { "今天应付" in it })
                ensure(restoredCheckout.diagnosticLabels.none { "test-user@example.com" in it })
                "PASS: manual journal, unique IDs, IPC isolation, 45s observation, no auto-Back, zh/en/ja quotes"
            } finally {
                val edit = prefs.edit().clear()
                for ((key, value) in saved) {
                    when (value) {
                        is String -> edit.putString(key, value)
                        is Int -> edit.putInt(key, value)
                        is Long -> edit.putLong(key, value)
                        is Boolean -> edit.putBoolean(key, value)
                    }
                }
                edit.commit()
                val gateEdit = gatePrefs.edit().clear()
                for ((key, value) in gateSaved) {
                    when (value) {
                        is String -> gateEdit.putString(key, value)
                        is Int -> gateEdit.putInt(key, value)
                        is Long -> gateEdit.putLong(key, value)
                        is Boolean -> gateEdit.putBoolean(key, value)
                    }
                }
                gateEdit.commit()
                val trialEdit = trialPrefs.edit().clear()
                for ((key, value) in trialSaved) {
                    when (value) {
                        is String -> trialEdit.putString(key, value)
                        is Int -> trialEdit.putInt(key, value)
                        is Long -> trialEdit.putLong(key, value)
                        is Boolean -> trialEdit.putBoolean(key, value)
                    }
                }
                trialEdit.commit()
                val checkoutEdit = checkoutPrefs.edit().clear()
                for ((key, value) in checkoutSaved) {
                    when (value) {
                        is String -> checkoutEdit.putString(key, value)
                        is Int -> checkoutEdit.putInt(key, value)
                        is Long -> checkoutEdit.putLong(key, value)
                        is Boolean -> checkoutEdit.putBoolean(key, value)
                    }
                }
                checkoutEdit.commit()
            }
        }.getOrElse { "FAIL: ${it.javaClass.simpleName}: ${it.message.orEmpty().take(120)}" }
        finish(0, Bundle().apply { putString("upgrade_probe_offline", report) })
    }

    /** Test APK and target APK only. Never installs a hook into Google One or Play. */
    private fun runControlledBilling() {
        val evidence = Bundle()
        val outcome = runCatching {
            val targetLoader = targetContext.classLoader
            val purchaseName = Purchase::class.java.name
            val hostName = ControlledAndroidBillingHost::class.java.name
            val hostLoader = object : DexClassLoader(
                context.packageCodePath + java.io.File.pathSeparator + targetContext.packageCodePath,
                targetContext.codeCacheDir.absolutePath,
                null,
                targetLoader,
            ) {
                override fun loadClass(name: String, resolve: Boolean): Class<*> {
                    if (name != purchaseName && name != hostName) return super.loadClass(name, resolve)
                    synchronized(this) {
                        val type = findLoadedClass(name) ?: findClass(name)
                        if (resolve) resolveClass(type)
                        return type
                    }
                }
            }
            val hostType = hostLoader.loadClass(hostName)
            val purchaseType = hostLoader.loadClass(purchaseName)
            val host = hostType.getConstructor().newInstance()
            val method = PurchasesResponseListener::class.java.getMethod(
                "onQueryPurchasesResponse",
                BillingResult::class.java,
                List::class.java,
            )
            check(host is PurchasesResponseListener)
            check(purchaseType !== Purchase::class.java)
            evidence.putString("classloader", "DISTINCT")
            evidence.putString("signature", method.toGenericString())

            fun purchase(state: Int, token: String = "controlled-token"): Any {
                val json = JSONObject(GoogleOneFakePurchase.payload(12345L).json)
                    .put("purchaseState", if (state == Purchase.PurchaseState.PENDING) 4 else 0)
                    .put("purchaseToken", token)
                return purchaseType.getConstructor(String::class.java, String::class.java)
                    .newInstance(json.toString(), "controlled-signature")
            }

            fun callback(items: List<Any>, code: Int = BillingClient.BillingResponseCode.OK) {
                val result = BillingResult.newBuilder().setResponseCode(code).build()
                method.invoke(host, result, items)
            }

            fun branch() = hostType.getField("branch").get(host) as String
            callback(listOf(purchase(Purchase.PurchaseState.PURCHASED)))
            check(branch() == "PURCHASED")
            evidence.putString("purchased", branch())
            callback(listOf(purchase(Purchase.PurchaseState.PENDING)))
            check(branch() == "PENDING")
            evidence.putString("pending", branch())

            val latch = CountDownLatch(1)
            Handler(Looper.getMainLooper()).post {
                try {
                    callback(listOf(purchase(Purchase.PurchaseState.PURCHASED)))
                } finally {
                    latch.countDown()
                }
            }
            check(latch.await(5, TimeUnit.SECONDS))
            check(hostType.getField("callbackOnMain").getBoolean(host))
            evidence.putString("thread", "MAIN")

            val incompatible = runCatching { callback(listOf(GoogleOneFakePurchase.create())) }.exceptionOrNull()
            check(incompatible is InvocationTargetException && incompatible.targetException is ClassCastException)
            evidence.putString("modulePurchase", "REJECTED_CLASS_CAST")
            val thrown = runCatching {
                callback(listOf(purchase(Purchase.PurchaseState.PURCHASED, "test-throw")))
            }.exceptionOrNull()
            check(thrown is InvocationTargetException && thrown.targetException is IllegalStateException)
            evidence.putString("exception", "ILLEGAL_STATE_CAUGHT")
            evidence.putString("callbacks", hostType.getField("calls").getInt(host).toString())
        }
        evidence.putString("result", if (outcome.isSuccess) "PASS" else "FAIL")
        outcome.exceptionOrNull()?.let { evidence.putString("error", it.toString().take(280)) }
        finish(0, evidence)
    }

    /** Production-device diagnostics: no actual checkout, no state reset, no credential or token reads. */
    private fun runReadonlyDiagnostics() {
        val context = targetContext
        val beganAt = SystemClock.elapsedRealtime()
        val results = linkedMapOf<String, String>()
        fun record(stage: String, summary: String) {
            results[stage] = summary
            Log.i("MaiHokuFuxiTest", "$stage: $summary")
        }
        fun check(name: String, block: () -> Unit) {
            val result = runCatching(block)
            record(name, if (result.isSuccess) "PASS" else "FAIL(${result.exceptionOrNull()?.javaClass?.simpleName})")
        }
        val connection = context.getSystemService(ConnectivityManager::class.java)
        val caps = connection.activeNetwork?.let(connection::getNetworkCapabilities)
        record(
            "device",
            "api=${Build.VERSION.SDK_INT} abi=${Build.SUPPORTED_ABIS.firstOrNull()} " +
                "validated=${caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)} " +
                "vpn=${caps?.hasTransport(NetworkCapabilities.TRANSPORT_VPN)} " +
                "play=${PlayBillingCompatibility.playStoreVersion(context)}",
        )

        check("free_trial_vs_renewal") {
            val trialLabels = listOf("免费试用 12 个月", "US$19.99/month", "Start free trial")
            val quote = CheckoutProrationQuote.parse(trialLabels)!!
            check(quote.advertisedTrialMonths == 12 && quote.firstPriceCandidate == null)
            check(PlayCheckoutSnapshot.analyze(trialLabels).amount == null)
            val today = CheckoutProrationQuote.parse(listOf("Today US$0.00", "US$19.99/month"))!!
            check(today.firstPriceCandidate == "US$0.00")
            check(PlayCheckoutSnapshot.analyze(listOf("今天应付", "NZ$0.00", "订阅")).amount == "0.00")
            check(
                CheckoutProrationQuote.parse(listOf("Today", "US$19.99 / month"))
                    ?.firstPriceCandidate == null,
            )
        }
        check("plan_a_deferred_observation") {
            val previous = setOf("g1.30gb", "g1.ai.pro")
            val expected = setOf("g1.ai.pro")
            val oldFingerprint = PlanAStageObservation.tokenFingerprint("synthetic-old-token")
            val pending = PlanAStageObservation.Pending("STRIP_BASE", previous, expected, 123L, oldFingerprint)
            val old = PlanAStageObservation.Observation(previous, true, oldFingerprint)
            check(
                PlanAStageObservation.reconcile(pending, listOf(old)) ==
                    PlanAStageObservation.State.POSSIBLY_DEFERRED,
            )
            check(
                PlanAStageObservation.reconcile(pending, listOf(old.copy(products = expected))) ==
                    PlanAStageObservation.State.OLD_TOKEN_REUSED,
            )
            check(
                PlanAStageObservation.reconcile(
                    pending,
                    listOf(
                        old.copy(
                            products = expected,
                            tokenFingerprint = PlanAStageObservation.tokenFingerprint("synthetic-new-token"),
                        ),
                    ),
                ) ==
                    PlanAStageObservation.State.EXPECTED_OBSERVED,
            )
        }
        check("sku_scope_isolation") {
            val a = GoogleOneSkuDiff.scopeKey(setOf("g1.a", "g1.b"), "play", 34, "zh-CN", "test-a")
            val b = GoogleOneSkuDiff.scopeKey(setOf("g1.b", "g1.a"), "play", 34, "zh-CN", "test-a")
            val c = GoogleOneSkuDiff.scopeKey(setOf("g1.a", "g1.b"), "play", 34, "zh-CN", "test-b")
            check(a == b && a != c)
        }
        check("play_cache_redaction") {
            val line = PlayLibraryRecord.safeLine(
                "subs:com.google.android.apps.subscriptions.red:g1.2tb:sample-private@example.invalid",
                true,
                1800000000000L,
                2,
            )!!
            check(line.contains("cacheAccountGroup=2") && !line.contains("@"))
        }
        check("plan_a_source_gate") {
            check(PlanAPurchaseSourceGate.needsExternalSourceCheck(0))
            check(!PlanAPurchaseSourceGate.canPrepare(0, false))
            check(PlanAPurchaseSourceGate.canPrepare(0, true))
            check(PlanAPurchaseSourceGate.canPrepare(1, false))
            check(!PlanAPurchaseSourceGate.allPlayPurchasesSettled(1, 0))
        }
        check("fake_purchase_constructor") {
            val fake = GoogleOneFakePurchase.create()
            check(fake.packageName == "com.google.android.apps.subscriptions.red")
            check(fake.products == listOf("g1.30tb"))
            check(fake.purchaseState == com.android.billingclient.api.Purchase.PurchaseState.PURCHASED)
            check(fake.isAcknowledged && fake.isAutoRenewing)
            check(fake.purchaseToken == "fake-ultra-token")
            check(fake.signature == "fake-signature")
        }

        val ipcStart = SystemClock.elapsedRealtime()
        val ipc = runCatching { PlayLibraryClient.inspect(context) }
        record(
            "play_ipc",
            "elapsedMs=${SystemClock.elapsedRealtime() - ipcStart} " +
                when {
                    ipc.isFailure -> "EXCEPTION(${ipc.exceptionOrNull()?.javaClass?.simpleName})"
                    ipc.getOrNull()?.startsWith("Play internal database") == true -> "OK(cache summary received; no raw lines exported)"
                    ipc.getOrNull()?.startsWith("Play's native database query returned") == true -> "OK(empty cache)"
                    ipc.getOrNull()?.startsWith("Play did not answer either read-only request") == true -> "NO_HOOK_RESPONSE_AFTER_RETRY"
                    ipc.getOrNull()?.startsWith("Play cache schema changed") == true -> "SCHEMA_CHANGED"
                    ipc.getOrNull()?.startsWith("Play-local query unavailable") == true -> "QUERY_FAILED"
                    else -> "OTHER(${ipc.getOrNull()?.take(85).orEmpty().replace('\n', ' ')})"
                },
        )

        val probeStarted = SystemClock.elapsedRealtime()
        val latch = CountDownLatch(1)
        var billingResult = "NO_CALLBACK"
        PlayBillingCompatibility.probe(context) { value ->
            billingResult = value
            latch.countDown()
        }
        val returned = latch.await(19, TimeUnit.SECONDS)
        record(
            "billing_in_module_process",
            "elapsedMs=${SystemClock.elapsedRealtime() - probeStarted} " +
                "callback=$returned details=${billingResult.replace('\n', ';').take(650)}",
        )
        record("total", "elapsedMs=${SystemClock.elapsedRealtime() - beganAt}; no checkout, no user-data mutation")
        finish(
            0,
            Bundle().apply {
                for ((key, value) in results) putString(key, value)
            },
        )
    }
}
