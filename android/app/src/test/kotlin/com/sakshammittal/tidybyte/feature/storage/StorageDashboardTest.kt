package com.sakshammittal.tidybyte.feature.storage

import android.database.sqlite.SQLiteException
import androidx.lifecycle.SavedStateHandle
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sakshammittal.tidybyte.core.data.api.CleanupKind
import com.sakshammittal.tidybyte.core.data.db.StorageDao
import com.sakshammittal.tidybyte.core.data.db.StorageSnapshot
import com.sakshammittal.tidybyte.core.data.prefs.AppSettings
import com.sakshammittal.tidybyte.core.data.prefs.PrefKeys
import com.sakshammittal.tidybyte.core.media.api.AccessState
import com.sakshammittal.tidybyte.core.media.api.MediaAccess
import com.sakshammittal.tidybyte.core.media.api.MediaItem
import com.sakshammittal.tidybyte.core.media.api.TrashedItem
import com.sakshammittal.tidybyte.core.work.snapshot.DeviceStorageSource
import com.sakshammittal.tidybyte.core.work.snapshot.LibraryKind
import com.sakshammittal.tidybyte.core.work.snapshot.LibraryStats
import com.sakshammittal.tidybyte.core.work.snapshot.ReclaimKind
import com.sakshammittal.tidybyte.fakes.FakeAccessRepository
import com.sakshammittal.tidybyte.fakes.FakeCleanupLedger
import com.sakshammittal.tidybyte.fakes.FakeMediaRepository
import com.sakshammittal.tidybyte.fakes.FakeStorageDao
import com.sakshammittal.tidybyte.fakes.mediaItem
import com.sakshammittal.tidybyte.fakes.testPreferences
import java.time.LocalDate
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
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
    private val preferences by lazy { testPreferences(tmp.root, appScope) }
    private var trashedRows: List<TrashedItem> = emptyList()
    private var snapshotWrites = 0

    @After
    fun tearDown() = appScope.cancel()

    private fun viewModel(
        items: List<MediaItem> = storageLibrary,
        access: AccessState = AccessState(MediaAccess.Full, canManageMedia = false, canNotify = false),
        storage: StorageDao = FakeStorageDao(),
        handle: SavedStateHandle = SavedStateHandle(),
        media: FakeMediaRepository = FakeMediaRepository(items),
        today: () -> Long = { LocalDate.now().toEpochDay() },
        subscribe: Boolean = true,
    ): StorageDashboardViewModel {
        val vm = StorageDashboardViewModel(
            handle = handle,
            media = media.apply { trashed = trashedRows },
            access = FakeAccessRepository(access),
            preferences = preferences,
            storage = storage,
            device = DeviceStorageSource { storageDevice },
            ledger = ledger,
            writeSnapshot = { snapshotWrites++ },
            appScope = appScope,
            today = today,
        )
        if (subscribe) appScope.launch { vm.state.collect {} }
        return vm
    }

    /** Runs the main looper for [seconds] of its clock, so a WhileSubscribed timeout can pass. */
    private fun idleFor(seconds: Long) {
        repeat(5) {
            Thread.sleep(20)
            ShadowLooper.idleMainLooper(seconds, TimeUnit.SECONDS)
        }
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

    /** SAFE-19: the flags follow the kind, the win and the group of the item with no size. */
    @Test
    fun anItemWithNoSizeFlagsItsKindWinAndGroupsSAFE19() {
        val screenshot = mediaItem(9, "Screenshot_9.png", "Pictures/Screenshots/", "image/png", 0, dateTakenMs = null)
        val figures = viewModel(items = storageLibrary + screenshot).await { it.figures != null }.figures!!
        assertEquals(setOf(LibraryKind.Screenshot), figures.unknownKinds)
        assertEquals(setOf(ReclaimKind.Screenshots), figures.unknownWins)
        assertTrue(figures.primaryMediaUnknown)
        assertEquals(listOf(StorageBucketer.SCREENSHOTS), figures.bySource.filter { it.sizeUnknown }.map { it.key })
        assertEquals(listOf(StorageBucketer.UNKNOWN), figures.byYear.filter { it.sizeUnknown }.map { it.key })
    }

    /** The device figures cover the primary volume only, so an SD card item stays out of the media split. */
    @Test
    fun theMediaSplitCountsOnlyThePrimaryVolume() {
        val sd = mediaItem(8, "IMG_8.jpg", sizeBytes = 50_000_000, volume = "1234-abcd")
        val figures = viewModel(items = storageLibrary + sd).await { it.figures != null }.figures!!
        assertEquals(storageLibrary.sumOf { it.sizeBytes }, figures.primaryMediaBytes)
        assertEquals(storageLibrary.sumOf { it.sizeBytes } + 50_000_000, figures.stats.mediaBytes)
    }

    /** A threshold change in Settings reaches the Large files win without a library change. */
    @Test
    fun aThresholdChangeReadsTheFiguresAgain() {
        val vm = viewModel()
        // The default 10 MB takes the 12 MB photo and the 300 MB video; 100 MB takes the video only.
        assertEquals(2, vm.await { it.figures != null }.figures!!.stats.largeFileCount)
        runBlocking { preferences.set(PrefKeys.largeFileThresholdMB, 100.0) }
        assertEquals(1, vm.await { it.figures?.stats?.largeFileCount == 1 }.figures!!.stats.largeFileCount)
    }

    /** A hidden tab keeps its ViewModel: it reads the library only while the screen is shown. */
    @Test
    fun aHiddenDashboardDoesNotReadTheLibrary() {
        val media = FakeMediaRepository(storageLibrary)
        val vm = viewModel(media = media, subscribe = false)
        val shown = appScope.launch { vm.state.collect {} }
        vm.await { it.figures != null }
        val reads = media.queryCalls
        runBlocking { shown.cancelAndJoin() }
        idleFor(6)
        runBlocking { media.emitChange() }
        idleFor(1)
        assertEquals(reads, media.queryCalls)
        // Shown again: one read.
        appScope.launch { vm.state.collect {} }
        vm.await { media.queryCalls == reads + 1 }
    }

    /** A failed history read keeps the dashboard up, with no trend. */
    @Test
    fun aHistoryReadErrorKeepsTheDashboard() {
        val broken = object : StorageDao by FakeStorageDao() {
            override fun since(fromDay: Long): Flow<List<StorageSnapshot>> = flow { throw SQLiteException("disk I/O error") }
        }
        val state = viewModel(storage = broken).await { it.figures != null }
        assertEquals(emptyList<StorageSnapshot>(), state.history)
    }

    /** The tab root outlives a day: the window moves with today, not with the day the ViewModel was made. */
    @Test
    fun theHistoryWindowFollowsToday() {
        val start = LocalDate.now().toEpochDay()
        var today = start
        val storage = FakeStorageDao(listOf(snapshot(start - 25, 1), snapshot(start, 2)))
        val vm = viewModel(storage = storage, today = { today })
        vm.await { it.history.size == 2 }
        today = start + 10
        runBlocking { storage.upsert(snapshot(start + 10, 3)) }
        assertEquals(listOf(start, start + 10), vm.await { it.history.lastOrNull()?.day == start + 10 }.history.map { it.day })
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
        trashedRows = listOf(TrashedItem(mediaItem(7, "IMG_7.jpg", sizeBytes = 5_000_000), 1_900_000_000L))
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
