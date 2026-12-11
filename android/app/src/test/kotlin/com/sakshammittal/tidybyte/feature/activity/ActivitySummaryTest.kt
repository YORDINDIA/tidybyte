package com.sakshammittal.tidybyte.feature.activity

import com.sakshammittal.tidybyte.core.data.api.CleanupKind
import com.sakshammittal.tidybyte.core.data.api.CleanupLedger
import com.sakshammittal.tidybyte.core.data.api.LedgerSummary
import com.sakshammittal.tidybyte.fakes.FakeCleanupLedger
import com.sakshammittal.tidybyte.fakes.mediaItem
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.shadows.ShadowLooper
import androidx.test.ext.junit.runners.AndroidJUnit4

/**
 * AND-39 (PRD §5): the lifetime, month and 30-day totals, the per-kind rows, the 25 most recent events, COMP-01 (the
 * summary holds the ledger's rows, compression included; the journal's own rules are in CleanupLedgerTest), and a
 * failed read that keeps the last good summary.
 */
@RunWith(AndroidJUnit4::class)
class ActivitySummaryTest {
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val now = 1_750_000_000_000L
    private val ledger = FakeCleanupLedger { now }

    @After
    fun tearDown() = appScope.cancel()

    private fun ActivityViewModel.await(condition: (ActivityState) -> Boolean): ActivityState {
        repeat(500) {
            ShadowLooper.idleMainLooper()
            val state = state.value
            if (condition(state)) return state
            Thread.sleep(10)
        }
        fail("State never matched: ${state.value}")
        error("unreachable")
    }

    private fun viewModel(source: CleanupLedger = ledger): ActivityViewModel {
        val vm = ActivityViewModel(source)
        appScope.launch { vm.state.collect {} }
        return vm
    }

    @Test
    fun totalsAndKindRowsNetTheRestore() {
        runBlocking {
            ledger.recordDeletion(CleanupKind.Screenshots, listOf(mediaItem(1, sizeBytes = 300), mediaItem(2, sizeBytes = 200)), now)
            ledger.record(CleanupKind.Restored, 1, 100, now)
        }
        val summary = viewModel().await { it.summary?.lifetimeItemCount == 1 }.summary!!
        assertEquals(400L, summary.lifetimeFreedBytes)
        assertEquals(1, summary.lifetimeItemCount)
        assertEquals(400L, summary.monthFreedBytes)
        assertEquals(400L, summary.last30DaysFreedBytes)
        assertEquals(listOf(CleanupKind.Screenshots, CleanupKind.Restored), summary.byKind.map { it.kind })
        assertEquals(listOf(500L, -100L), summary.byKind.map { it.bytes })
    }

    @Test
    fun activeDaysCountTheDaysWithActivity() {
        runBlocking { ledger.record(CleanupKind.Blurry, 3, 900, now) }
        val summary = viewModel().await { it.summary != null }.summary!!
        assertEquals(1, ActivityFigures.activeDays(summary))
        assertEquals(30, summary.daily.size)
    }

    @Test
    fun recentListIsTheLatest25() {
        runBlocking { repeat(30) { ledger.record(CleanupKind.Swipe, 1, it.toLong(), now + it) } }
        val summary = viewModel().await { it.summary?.lifetimeItemCount == 30 }.summary!!
        val recent = ActivityFigures.recent(summary)
        assertEquals(25, recent.size)
        assertEquals(now + 29, recent.first().atMs)
    }

    /** PRD §5: a failed read keeps the last totals on screen and marks them stale. */
    @Test
    fun aFailedReadKeepsTheLastTotals() {
        val good = LedgerSummary(lifetimeFreedBytes = 700, lifetimeItemCount = 7)
        val failing = object : CleanupLedger by ledger {
            override val summary: Flow<LedgerSummary> = flow {
                emit(good)
                throw IllegalStateException("read failed")
            }
        }
        val state = viewModel(failing).await { it.stale }
        assertEquals(good, state.summary)
    }
}
