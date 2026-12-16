package io.github.xiaotong6666.maihoku.features.googleone.query

import com.android.billingclient.api.BillingClient
import com.android.billingclient.api.ProductDetails
import com.android.billingclient.api.QueryProductDetailsParams

/** Single-shot Play product refresh. Callers decide whether updated terms are acceptable. */
internal object GoogleOneProductDetailsQuery {
    sealed interface Result {
        data class Success(val products: Map<String, ProductDetails>) : Result
        data class Failed(val code: Int, val message: String) : Result
        data class Threw(val error: Throwable) : Result
    }

    fun params(skus: Collection<String>): QueryProductDetailsParams {
        val products = skus.map { sku ->
            QueryProductDetailsParams.Product.newBuilder()
                .setProductId(sku).setProductType(BillingClient.ProductType.SUBS).build()
        }
        return QueryProductDetailsParams.newBuilder().setProductList(products).build()
    }

    fun fetch(
        billing: BillingClient,
        skus: Collection<String>,
        isCurrent: () -> Boolean,
        onResult: (Result) -> Unit,
    ) {
        try {
            billing.queryProductDetailsAsync(
                params(skus),
            ) { response, details ->
                if (!isCurrent()) return@queryProductDetailsAsync
                onResult(
                    if (response.responseCode == BillingClient.BillingResponseCode.OK) {
                        Result.Success(details.productDetailsList.associateBy { it.productId })
                    } else {
                        Result.Failed(response.responseCode, response.debugMessage)
                    },
                )
            }
        } catch (error: Throwable) {
            if (isCurrent()) onResult(Result.Threw(error))
        }
    }
}
