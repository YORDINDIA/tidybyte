package com.sakshammittal.tidybyte.feature.settings.tips

import android.app.Activity
import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import com.sakshammittal.tidybyte.R
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Buy Me a Coffee: three consumable in-app tips. Play payments policy rules out an external tip link, so tips go
 * through Google Play Billing. A tip unlocks nothing, and each purchase is consumed so it can be bought again.
 */
object Tips {
    val PRODUCT_IDS = listOf("tip.small", "tip.medium", "tip.large")

    @StringRes
    fun name(productId: String): Int = when (productId) {
        "tip.medium" -> R.string.medium_coffee
        "tip.large" -> R.string.large_coffee
        else -> R.string.small_coffee
    }
}

/** A tip as the store sells it. [price] is formatted by Play for the user's country. */
data class TipProduct(val id: String, val price: String, val priceMicros: Long)

sealed interface TipResult {
    data object Purchased : TipResult
    data object Pending : TipResult
    data object Cancelled : TipResult
    data object Failed : TipResult
}

/** The store boundary. [PlayTipBilling] is the real one; tests use a fake. */
interface TipBilling {
    /** The tips the store sells. Empty when the store is not reachable. */
    suspend fun products(): List<TipProduct>

    suspend fun purchase(activity: Activity, productId: String): TipResult

    /** Consumes purchases that completed outside [purchase]. True when one was consumed. */
    suspend fun consumePending(): Boolean

    fun close()
}

sealed interface TipState {
    data object Loading : TipState
    data object Ready : TipState
    data object Unavailable : TipState
    data class Purchasing(val productId: String) : TipState
    data object Pending : TipState
    data object Thanked : TipState
    data object Failed : TipState
}

class TipJarViewModel(private val billing: TipBilling) : ViewModel() {
    private val _state = MutableStateFlow<TipState>(TipState.Loading)
    val state: StateFlow<TipState> = _state.asStateFlow()

    private val _products = MutableStateFlow<List<TipProduct>>(emptyList())
    val products: StateFlow<List<TipProduct>> = _products.asStateFlow()

    suspend fun load() {
        if (_state.value is TipState.Purchasing) return
        _products.value = billing.products().sortedBy { it.priceMicros }
        _state.value = if (_products.value.isEmpty()) TipState.Unavailable else TipState.Ready
    }

    /** Ignored while another purchase runs, so a double tap starts one purchase. */
    suspend fun purchase(activity: Activity, productId: String) {
        if (_state.value is TipState.Purchasing) return
        _state.value = TipState.Purchasing(productId)
        _state.value = when (billing.purchase(activity, productId)) {
            TipResult.Purchased -> TipState.Thanked
            TipResult.Pending -> TipState.Pending
            TipResult.Cancelled -> TipState.Ready
            TipResult.Failed -> TipState.Failed
        }
    }

    /** Finishes a pending or interrupted purchase when the user comes back to the app. */
    suspend fun onResume() {
        if (billing.consumePending() && _state.value == TipState.Pending) _state.value = TipState.Thanked
        if (_state.value == TipState.Unavailable) load()
    }

    override fun onCleared() = billing.close()
}
