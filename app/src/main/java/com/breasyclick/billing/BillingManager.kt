package com.breasyclick.billing

import android.app.Activity
import android.content.Context
import com.android.billingclient.api.BillingClient
import com.android.billingclient.api.BillingClientStateListener
import com.android.billingclient.api.BillingFlowParams
import com.android.billingclient.api.BillingResult
import com.android.billingclient.api.PendingPurchasesParams
import com.android.billingclient.api.Purchase
import com.android.billingclient.api.PurchasesUpdatedListener
import com.android.billingclient.api.QueryProductDetailsParams
import com.android.billingclient.api.QueryPurchasesParams
import com.breasyclick.model.Plan
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import timber.log.Timber

class BillingManager(context: Context) : PurchasesUpdatedListener {

    private val _plan = MutableStateFlow(Plan.FREE)
    val plan: StateFlow<Plan> = _plan

    private val client: BillingClient = BillingClient.newBuilder(context.applicationContext)
        .setListener(this)
        .enablePendingPurchases(PendingPurchasesParams.newBuilder().enableOneTimeProducts().build())
        .build()

    fun connect() {
        if (client.isReady) {
            refreshPurchases()
            return
        }
        client.startConnection(object : BillingClientStateListener {
            override fun onBillingSetupFinished(result: BillingResult) {
                if (result.responseCode == BillingClient.BillingResponseCode.OK) {
                    refreshPurchases()
                } else {
                    Timber.w("Billing setup falhou: %s", result.debugMessage)
                }
            }

            override fun onBillingServiceDisconnected() {
                Timber.w("Billing desconectado")
            }
        })
    }

    override fun onPurchasesUpdated(result: BillingResult, purchases: MutableList<Purchase>?) {
        if (result.responseCode == BillingClient.BillingResponseCode.OK && purchases != null) {
            updatePlanFromPurchases(purchases)
        } else if (result.responseCode != BillingClient.BillingResponseCode.USER_CANCELED) {
            Timber.w("onPurchasesUpdated: %s", result.debugMessage)
        }
    }

    fun refreshPurchases() {
        val params = QueryPurchasesParams.newBuilder()
            .setProductType(BillingClient.ProductType.SUBS)
            .build()
        client.queryPurchasesAsync(params) { result, purchases ->
            if (result.responseCode == BillingClient.BillingResponseCode.OK) {
                updatePlanFromPurchases(purchases)
            } else {
                Timber.w("queryPurchases falhou: %s", result.debugMessage)
            }
        }
    }

    fun launchSubscription(activity: Activity, productId: String) {
        val productList = listOf(
            QueryProductDetailsParams.Product.newBuilder()
                .setProductId(productId)
                .setProductType(BillingClient.ProductType.SUBS)
                .build()
        )
        val params = QueryProductDetailsParams.newBuilder().setProductList(productList).build()
        client.queryProductDetailsAsync(params) { result, detailsList ->
            if (result.responseCode != BillingClient.BillingResponseCode.OK || detailsList.isEmpty()) {
                Timber.w("queryProductDetails falhou: %s", result.debugMessage)
                return@queryProductDetailsAsync
            }
            val productDetails = detailsList.first()
            val offerToken = productDetails.subscriptionOfferDetails?.firstOrNull()?.offerToken
            if (offerToken == null) {
                Timber.w("Produto sem offerToken (configure oferta no Play Console): %s", productId)
                return@queryProductDetailsAsync
            }
            val productParams = BillingFlowParams.ProductDetailsParams.newBuilder()
                .setProductDetails(productDetails)
                .setOfferToken(offerToken)
                .build()
            val flowParams = BillingFlowParams.newBuilder()
                .setProductDetailsParamsList(listOf(productParams))
                .build()
            client.launchBillingFlow(activity, flowParams)
        }
    }

    private fun updatePlanFromPurchases(purchases: List<Purchase>) {
        val hasActive = purchases.any { purchase ->
            purchase.purchaseState == Purchase.PurchaseState.PURCHASED &&
                purchase.products.any { it == SKU_MONTHLY || it == SKU_YEARLY }
        }
        // Assinatura Play atual mapeia para PRO. PLUS será concedido por entitlement de conta/backend.
        _plan.value = if (hasActive) Plan.PRO else Plan.FREE
    }

    companion object {
        const val SKU_MONTHLY = "breasyclick_monthly"
        const val SKU_YEARLY = "breasyclick_yearly"
    }
}
