package com.sakshammittal.tidybyte.feature.settings.tips

import android.app.Activity
import android.os.Looper
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf

/** The tip jar state machine: load, purchase outcomes, the double-tap guard, and leftover purchases on resume. */
@RunWith(AndroidJUnit4::class)
class TipJarViewModelTest {
    private val activity: Activity = Robolectric.buildActivity(Activity::class.java).get()

    private class FakeBilling(
        var available: List<TipProduct> = listOf(
            TipProduct("tip.large", "$4.99", 4_990_000),
            TipProduct("tip.small", "$0.99", 990_000),
            TipProduct("tip.medium", "$2.99", 2_990_000),
        ),
        var result: TipResult = TipResult.Purchased,
        var leftovers: Boolean = false,
    ) : TipBilling {
        var purchases = 0
        var gate: CompletableDeferred<Unit>? = null
        var consumeCalls = 0
        override suspend fun products(): List<TipProduct> = available
        override suspend fun purchase(activity: Activity, productId: String): TipResult {
            purchases++
            gate?.await()
            return result
        }
        override suspend fun consumePending(): Boolean {
            consumeCalls++
            return leftovers
        }
        override fun close() = Unit
    }

    @Test
    fun loadSortsTipsByPrice() = runBlocking {
        val vm = TipJarViewModel(FakeBilling())
        vm.load()
        assertEquals(TipState.Ready, vm.state.value)
        assertEquals(listOf("tip.small", "tip.medium", "tip.large"), vm.products.value.map { it.id })
    }

    @Test
    fun noProductsIsUnavailable() = runBlocking {
        val vm = TipJarViewModel(FakeBilling(available = emptyList()))
        vm.load()
        assertEquals(TipState.Unavailable, vm.state.value)
    }

    @Test
    fun purchaseThanks() = runBlocking {
        val vm = TipJarViewModel(FakeBilling())
        vm.load()
        vm.purchase(activity, "tip.small")
        assertEquals(TipState.Thanked, vm.state.value)
    }

    @Test
    fun cancelReturnsToReady() = runBlocking {
        val vm = TipJarViewModel(FakeBilling(result = TipResult.Cancelled))
        vm.load()
        vm.purchase(activity, "tip.small")
        assertEquals(TipState.Ready, vm.state.value)
    }

    @Test
    fun failureShowsFailed() = runBlocking {
        val vm = TipJarViewModel(FakeBilling(result = TipResult.Failed))
        vm.load()
        vm.purchase(activity, "tip.small")
        assertEquals(TipState.Failed, vm.state.value)
    }

    @Test
    fun pendingThenResumeConsumesAndThanks() = runBlocking {
        val billing = FakeBilling(result = TipResult.Pending)
        val vm = TipJarViewModel(billing)
        vm.load()
        vm.purchase(activity, "tip.small")
        assertEquals(TipState.Pending, vm.state.value)
        billing.leftovers = true
        vm.onResume()
        assertEquals(1, billing.consumeCalls)
        assertEquals(TipState.Thanked, vm.state.value)
    }

    @Test
    fun buyRunsInTheViewModelScope() = runBlocking {
        val vm = TipJarViewModel(FakeBilling())
        vm.load()
        vm.buy(activity, "tip.small")
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(TipState.Thanked, vm.state.value)
    }

    @Test
    fun cancelledPurchaseDoesNotStayPurchasing() = runBlocking {
        val billing = FakeBilling().apply { gate = CompletableDeferred() }
        val vm = TipJarViewModel(billing)
        vm.load()
        val job = launch { vm.purchase(activity, "tip.small") }
        yield()
        job.cancel()
        job.join()
        assertEquals(TipState.Ready, vm.state.value)
    }

    @Test
    fun secondTapWhilePurchasingIsIgnored() = runBlocking {
        val billing = FakeBilling().apply { gate = CompletableDeferred() }
        val vm = TipJarViewModel(billing)
        vm.load()
        val first = launch { vm.purchase(activity, "tip.small") }
        yield()
        assertEquals(TipState.Purchasing("tip.small"), vm.state.value)
        vm.purchase(activity, "tip.medium")
        billing.gate!!.complete(Unit)
        first.join()
        assertEquals(1, billing.purchases)
        assertTrue(vm.state.value == TipState.Thanked)
    }
}
