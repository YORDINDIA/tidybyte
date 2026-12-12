package com.sakshammittal.tidybyte.feature.settings.tips

import android.app.Activity
import android.content.Context
import com.android.billingclient.api.BillingClient
import com.android.billingclient.api.BillingClientStateListener
import com.android.billingclient.api.BillingFlowParams
import com.android.billingclient.api.BillingResult
import com.android.billingclient.api.ConsumeParams
import com.android.billingclient.api.PendingPurchasesParams
import com.android.billingclient.api.ProductDetails
import com.android.billingclient.api.Purchase
import com.android.billingclient.api.PurchasesUpdatedListener
import com.android.billingclient.api.QueryProductDetailsParams
import com.android.billingclient.api.QueryPurchasesParams
import com.android.billingclient.api.consumePurchase
import com.android.billingclient.api.queryProductDetails
import com.android.billingclient.api.queryPurchasesAsync
import kotlinx.coroutines.CompletableDeferred
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Google Play Billing for the tips. Billing talks to the Play Store app over IPC, so the app keeps no INTERNET
 * permission. Callbacks arrive on the main thread.
 */
class PlayTipBilling(context: Context) : TipBilling, PurchasesUpdatedListener {
    private val client: BillingClient = BillingClient.newBuilder(context.applicationContext)
        .setListener(this)
        .enablePendingPurchases(PendingPurchasesParams.newBuilder().enableOneTimeProducts().build())
        .build()

    private var details: Map<String, ProductDetails> = emptyMap()
    private var inFlight: CompletableDeferred<TipResult>? = null

    /** Play answers a second startConnection() during connecting with an error, so connections are serialized. */
    private val connecting = Mutex()

    private suspend fun connect(): Boolean = connecting.withLock {
        if (client.isReady) return@withLock true
        suspendCancellableCoroutine { cont ->
            client.startConnection(object : BillingClientStateListener {
                override fun onBillingSetupFinished(result: BillingResult) {
                    if (cont.isActive) cont.resume(result.responseCode == BillingClient.BillingResponseCode.OK)
                }

                override fun onBillingServiceDisconnected() {
                    if (cont.isActive) cont.resume(false)
                }
            })
        }
    }

    override suspend fun products(): List<TipProduct> {
        if (!connect()) return emptyList()
        val params = QueryProductDetailsParams.newBuilder()
            .setProductList(
                Tips.PRODUCT_IDS.map {
                    QueryProductDetailsParams.Product.newBuilder()
                        .setProductId(it)
                        .setProductType(BillingClient.ProductType.INAPP)
                        .build()
                },
            )
            .build()
        val result = client.queryProductDetails(params)
        if (result.billingResult.responseCode != BillingClient.BillingResponseCode.OK) return emptyList()
        val list = result.productDetailsList.orEmpty()
        details = list.associateBy { it.productId }
        return list.mapNotNull { product ->
            val offer = product.oneTimePurchaseOfferDetailsList?.firstOrNull() ?: return@mapNotNull null
            TipProduct(product.productId, offer.formattedPrice, offer.priceAmountMicros)
        }
    }

    override suspend fun purchase(activity: Activity, productId: String): TipResult {
        val product = details[productId] ?: return TipResult.Failed
        if (!connect()) return TipResult.Failed
        val offerToken = product.oneTimePurchaseOfferDetailsList?.firstOrNull()?.offerToken
        val productParams = BillingFlowParams.ProductDetailsParams.newBuilder()
            .setProductDetails(product)
            .apply { if (offerToken != null) setOfferToken(offerToken) }
            .build()
        val pending = CompletableDeferred<TipResult>()
        inFlight = pending
        val launch = client.launchBillingFlow(activity, BillingFlowParams.newBuilder().setProductDetailsParamsList(listOf(productParams)).build())
        when (launch.responseCode) {
            BillingClient.BillingResponseCode.OK -> Unit
            BillingClient.BillingResponseCode.USER_CANCELED -> pending.complete(TipResult.Cancelled)
            BillingClient.BillingResponseCode.ITEM_ALREADY_OWNED -> {
                // An earlier tip of this size was never consumed. Consume it, then the user can tip again.
                consumePending()
                pending.complete(TipResult.Failed)
            }
            else -> pending.complete(TipResult.Failed)
        }
        return try {
            val result = pending.await()
            if (result == TipResult.Purchased) consumePending()
            result
        } finally {
            inFlight = null
        }
    }

    override fun onPurchasesUpdated(result: BillingResult, purchases: MutableList<Purchase>?) {
        val tips = purchases.orEmpty().filter { purchase -> purchase.products.any { it in Tips.PRODUCT_IDS } }
        val outcome = when {
            result.responseCode == BillingClient.BillingResponseCode.USER_CANCELED -> TipResult.Cancelled
            result.responseCode != BillingClient.BillingResponseCode.OK -> TipResult.Failed
            tips.any { it.purchaseState == Purchase.PurchaseState.PURCHASED } -> TipResult.Purchased
            tips.any { it.purchaseState == Purchase.PurchaseState.PENDING } -> TipResult.Pending
            else -> TipResult.Failed
        }
        val waiting = inFlight
        if (waiting != null) {
            waiting.complete(outcome)
        } else {
            // A pending tip completed while no purchase sheet was open: consume it now.
            tips.filter { it.purchaseState == Purchase.PurchaseState.PURCHASED }.forEach { purchase ->
                client.consumeAsync(ConsumeParams.newBuilder().setPurchaseToken(purchase.purchaseToken).build()) { _, _ -> }
            }
        }
    }

    override suspend fun consumePending(): Boolean {
        if (!connect()) return false
        val owned = client.queryPurchasesAsync(
            QueryPurchasesParams.newBuilder().setProductType(BillingClient.ProductType.INAPP).build(),
        )
        var consumed = false
        owned.purchasesList
            .filter { purchase -> purchase.purchaseState == Purchase.PurchaseState.PURCHASED && purchase.products.any { it in Tips.PRODUCT_IDS } }
            .forEach { purchase ->
                val done = client.consumePurchase(ConsumeParams.newBuilder().setPurchaseToken(purchase.purchaseToken).build())
                if (done.billingResult.responseCode == BillingClient.BillingResponseCode.OK) consumed = true
            }
        return consumed
    }

    override fun close() = client.endConnection()
}
