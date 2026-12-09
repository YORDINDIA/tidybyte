package com.sakshammittal.tidybyte.feature.storage

import androidx.lifecycle.SavedStateHandle
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sakshammittal.tidybyte.core.data.api.CleanupKind
import com.sakshammittal.tidybyte.core.data.prefs.AppSettings
import com.sakshammittal.tidybyte.core.media.api.AccessState
import com.sakshammittal.tidybyte.core.media.api.MediaAccess
import com.sakshammittal.tidybyte.core.media.api.MediaItem
import com.sakshammittal.tidybyte.core.work.snapshot.DeviceStorageSource
import com.sakshammittal.tidybyte.core.work.snapshot.LibraryStats
import com.sakshammittal.tidybyte.fakes.FakeAccessRepository
import com.sakshammittal.tidybyte.fakes.FakeCleanupLedger
import com.sakshammittal.tidybyte.fakes.FakeMediaRepository
import com.sakshammittal.tidybyte.fakes.FakeStorageDao
import com.sakshammittal.tidybyte.fakes.mediaItem
import com.sakshammittal.tidybyte.fakes.testPreferences
import java.time.LocalDate
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.shadows.ShadowLooper

private fun LibraryStats.sortedKeys() = copy(buckets = buckets.map { it.copy(keys = it.keys.sorted()) })

/**
 * AND-37 (PRD §4.1): the dashboard totals equal [LibraryStats] on the same items, partial access and unknown sizes are
 * flagged, the breakdown mode is kept, the history is the last 30 days, and a refresh writes the snapshot first.
 */
@RunWith(AndroidJUnit4::class)
class StorageDashboardTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val ledger = FakeCleanupLedger()
    private val trash = object : TrashedItems {
        var items: List<TrashedItem> = emptyList()
        override suspend fun list(): List<TrashedItem> = items
    }
    private var snapshotWrites = 0

    @After
    fun tearDown() = appScope.cancel()

    private fun viewModel(
        items: List<MediaItem> = storageLibrary,
        access: AccessState = AccessState(MediaAccess.Full, canManageMedia = false, canNotify = false),
        storage: FakeStorageDao = FakeStorageDao(),
        handle: SavedStateHandle = SavedStateHandle(),
    ): StorageDashboardViewModel {
        val vm = StorageDashboardViewModel(
            handle = handle,
            media = FakeMediaRepository(items),
            access = FakeAccessRepository(access),
            preferences = testPreferences(tmp.root, appScope),
            storage = storage,
            device = DeviceStorageSource { storageDevice },
            ledger = ledger,
            trash = trash,
            writeSnapshot = { snapshotWrites++ },
            appScope = appScope,
        )
        appScope.launch { vm.state.collect {} }
        return vm
    }

    /** The VM collects on the main looper: drain it while the DataStore and the IO reads finish. */
    private fun StorageDashboardViewModel.await(condition: (StorageDashboardState) -> Boolean): StorageDashboardState {
        repeat(500) {
            ShadowLooper.idleMainLooper()
            val state = state.value
            if (condition(state)) return state
            Thread.sleep(10)
        }
        fail("State never matched: ${state.value}")
        error("unreachable")
    }

    @Test
    fun totalsEqualLibraryStatsOnTheSameItems() {
        val state = viewModel().await { it.figures != null && it.device != null }
        val expected = LibraryStats.build(storageLibrary, AppSettings().largeFileThresholdBytes, storageDevice)
        // The query order decides the keys' order inside a bucket; the membership and the totals are the contract.
        assertEquals(expected.sortedKeys(), state.figures!!.stats.sortedKeys())
        assertEquals(storageDevice, state.device)
        assertEquals(false, state.figures!!.sizeUnknown)
    }

    @Test
    fun anItemWithNoSizeMakesTheTotalUnknown() {
        val withUnknown = storageLibrary + mediaItem(6, "IMG_6.jpg", sizeBytes = 0)
        val state = viewModel(items = withUnknown).await { it.figures != null }
        assertTrue(state.figures!!.sizeUnknown)
    }

    @Test
    fun partialAccessIsFlagged() {
        val partial = AccessState(MediaAccess.Partial, canManageMedia = false, canNotify = false)
        val state = viewModel(access = partial).await { it.figures != null }
        assertTrue(state.partial)
    }

    @Test
    fun theBreakdownModeIsKeptInTheSavedState() {
        val handle = SavedStateHandle()
        val vm = viewModel(handle = handle)
        assertEquals(BreakdownMode.Source, vm.await { true }.mode)
        vm.setMode(BreakdownMode.Year)
        assertEquals(BreakdownMode.Year, vm.await { it.mode == BreakdownMode.Year }.mode)
        assertEquals(BreakdownMode.Year, handle.get<BreakdownMode>("breakdownMode"))
    }

    @Test
    fun historyIsTheLastThirtyDaysOldestFirst() {
        val today = LocalDate.now().toEpochDay()
        val storage = FakeStorageDao(
            listOf(snapshot(today - 40, 1), snapshot(today - 2, 2), snapshot(today, 3)),
        )
        val state = viewModel(storage = storage).await { it.history.isNotEmpty() }
        assertEquals(listOf(today - 2, today), state.history.map { it.day })
    }

    @Test
    fun trashedItemsAreListed() {
        trash.items = listOf(TrashedItem(mediaItem(7, "IMG_7.jpg", sizeBytes = 5_000_000), 1_900_000_000L))
        val state = viewModel().await { it.trashed.isNotEmpty() }
        assertEquals(listOf(7L), state.trashed.map { it.item.id })
    }

    @Test
    fun lifetimeSavingsComeFromTheLedger() {
        runBlocking { ledger.record(CleanupKind.Screenshots, 2, 500) }
        val state = viewModel().await { it.lifetimeItemCount == 2 }
        assertEquals(500L, state.lifetimeFreedBytes)
    }

    @Test
    fun refreshWritesTheSnapshotThenReloadsTheFigures() {
        val vm = viewModel()
        vm.await { it.figures != null }
        vm.refresh()
        vm.await { !it.refreshing && snapshotWrites == 1 }
        assertEquals(1, snapshotWrites)
        assertNotNull(vm.state.value.figures)
    }
}
