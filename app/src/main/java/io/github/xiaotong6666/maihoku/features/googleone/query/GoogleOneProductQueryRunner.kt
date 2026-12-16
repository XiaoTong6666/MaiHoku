package io.github.xiaotong6666.maihoku.features.googleone.query

import android.os.Handler
import android.os.SystemClock
import com.android.billingclient.api.BillingClient
import com.android.billingclient.api.ProductDetails
import com.android.billingclient.api.ProductDetailsResponseListener
import com.android.billingclient.api.UnfetchedProduct
import io.github.xiaotong6666.maihoku.features.billing.BillingDiagnostics
import io.github.xiaotong6666.maihoku.features.billing.BillingQueryRetryPolicy
import io.github.xiaotong6666.maihoku.features.googleone.catalog.GoogleOneSkuParser
import java.util.concurrent.atomic.AtomicBoolean
import io.github.xiaotong6666.maihoku.MaiHokuLog as Log

/** Executes a bounded product scan. UI, cache, and offer selection remain with the caller. */
internal class GoogleOneProductQueryRunner(
    private val billing: BillingClient,
    private val requestId: Int,
    productIds: List<String>,
    private val report: GoogleOneQueryReport,
    private val handler: Handler,
    private val isCurrent: () -> Boolean,
    private val toReportOffers: (ProductDetails) -> List<GoogleOneQueryReport.Offer>,
    private val onBatchCommitted: (List<ProductDetails>, List<GoogleOneQueryReport.Offer>) -> Unit,
    private val onFailure: (index: Int, code: Int, message: String, timedOut: Boolean) -> Unit,
    private val onComplete: (List<ProductDetails>) -> Unit,
) {
    private val batches = productIds.chunked(GoogleOneSkuParser.BATCH_SIZE)
    private val attempts = IntArray(batches.size)
    private val retryQueue = ArrayDeque<Int>()
    private val found = LinkedHashMap<String, ProductDetails>()
    private val scheduled = mutableSetOf<Runnable>()
    private var nextIndex = 0
    private var active = 0
    private var completed = 0
    private var stopped = false
    private var pumpScheduled = false
    private var concurrency = MAX_CONCURRENCY
    private var nextLaunchAt = 0L
    private var pauseUntil = 0L

    fun start() {
        BillingDiagnostics.event(
            "GoogleOne",
            "query_begin",
            "request=$requestId skus=${batches.sumOf { it.size }} batches=${batches.size}",
        )
        pump()
    }

    fun cancel() {
        stopped = true
        scheduled.forEach(handler::removeCallbacks)
        scheduled.clear()
    }

    private fun schedule(delay: Long, task: () -> Unit): Runnable {
        lateinit var runnable: Runnable
        runnable = Runnable {
            scheduled.remove(runnable)
            task()
        }
        scheduled.add(runnable)
        handler.postDelayed(runnable, delay)
        return runnable
    }

    private fun available() = !stopped && isCurrent() && report.status == "running"

    private fun stopOnFailure(index: Int, code: Int, message: String) {
        if (!available()) return
        stopped = true
        report.recordBatch(batches[index], code, emptyList(), emptyList())
        onFailure(index, code, message, code == BillingClient.BillingResponseCode.SERVICE_TIMEOUT)
    }

    private fun onBatchResult(
        index: Int,
        code: Int,
        message: String,
        returned: List<ProductDetails>,
        unfetched: Map<String, Int> = emptyMap(),
    ) {
        if (!available()) return
        BillingDiagnostics.event(
            "GoogleOne",
            "query_batch",
            "index=${index + 1}/${batches.size} code=$code returned=${returned.size} " +
                "unfetched=${unfetched.size} retry=${attempts[index]}",
        )
        if (unfetched.isNotEmpty()) {
            fun name(code: Int) = when (code) {
                UnfetchedProduct.StatusCode.INVALID_PRODUCT_ID_FORMAT -> "INVALID_PRODUCT_ID_FORMAT"
                UnfetchedProduct.StatusCode.PRODUCT_NOT_FOUND -> "PRODUCT_NOT_FOUND"
                UnfetchedProduct.StatusCode.NO_ELIGIBLE_OFFER -> "NO_ELIGIBLE_OFFER"
                else -> "UNKNOWN"
            }
            BillingDiagnostics.event(
                "GoogleOne",
                "query_unfetched",
                "batch=${index + 1} statusCounts=${unfetched.values.groupingBy { it }.eachCount().toSortedMap()} " +
                    "items=" + unfetched.entries.take(20).joinToString { "${it.key}:${name(it.value)}(${it.value})" },
            )
        }
        if (code != BillingClient.BillingResponseCode.OK) {
            if (BillingQueryRetryPolicy.retry(code, attempts[index], MAX_RETRIES)) {
                attempts[index]++
                concurrency = 1
                report.recordBillingEvent("query_retry", code)
                retryQueue.addLast(index)
                pauseUntil = maxOf(pauseUntil, SystemClock.uptimeMillis() + 500L * attempts[index])
                pump()
            } else {
                stopOnFailure(index, code, message)
            }
            return
        }
        val requested = batches[index]
        val actual = returned.filter { it.productId in requested }
        val offers = actual.flatMap(toReportOffers)
        report.recordBatch(requested, code, returned.map { it.productId }, offers, unfetched)
        actual.forEach { found[it.productId] = it }
        onBatchCommitted(actual, offers)
        completed++
        pump()
    }

    private fun launchBatch(index: Int) {
        active++
        nextLaunchAt = SystemClock.uptimeMillis() + LAUNCH_INTERVAL_MS
        val finished = AtomicBoolean(false)
        val watchdog = schedule(BATCH_TIMEOUT_MS) {
            if (!finished.compareAndSet(false, true)) return@schedule
            active--
            onBatchResult(index, BillingClient.BillingResponseCode.SERVICE_TIMEOUT, "", emptyList())
        }
        try {
            billing.queryProductDetailsAsync(
                GoogleOneProductDetailsQuery.params(batches[index]),
                ProductDetailsResponseListener { result, details ->
                    handler.post {
                        if (!finished.compareAndSet(false, true)) return@post
                        handler.removeCallbacks(watchdog)
                        scheduled.remove(watchdog)
                        active--
                        onBatchResult(
                            index,
                            result.responseCode,
                            result.debugMessage,
                            details.productDetailsList,
                            details.unfetchedProductList.associate { it.productId to it.statusCode },
                        )
                    }
                },
            )
        } catch (error: Throwable) {
            if (finished.compareAndSet(false, true)) {
                handler.removeCallbacks(watchdog)
                scheduled.remove(watchdog)
                active--
                Log.w("GoogleOneProductQuery", "Product query failed", error)
                onBatchResult(
                    index,
                    BillingClient.BillingResponseCode.ERROR,
                    error.javaClass.simpleName,
                    emptyList(),
                )
            }
        }
    }

    private fun pump() {
        if (!available()) return
        if (completed == batches.size && active == 0) {
            cancel()
            onComplete(found.values.toList())
            return
        }
        if (pumpScheduled || active >= concurrency || (retryQueue.isEmpty() && nextIndex == batches.size)) return
        val now = SystemClock.uptimeMillis()
        val delay = maxOf(nextLaunchAt - now, pauseUntil - now, 0L)
        if (delay > 0L) {
            pumpScheduled = true
            schedule(delay) {
                pumpScheduled = false
                pump()
            }
            return
        }
        val index = if (retryQueue.isEmpty()) nextIndex++ else retryQueue.removeFirst()
        launchBatch(index)
        pump()
    }

    private companion object {
        const val MAX_CONCURRENCY = 2
        const val MAX_RETRIES = 2
        const val LAUNCH_INTERVAL_MS = 100L
        const val BATCH_TIMEOUT_MS = 20_000L
    }
}
