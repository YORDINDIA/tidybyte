package com.sakshammittal.tidybyte.feature.storage

import android.os.Bundle
import android.os.Parcel
import androidx.lifecycle.SavedStateHandle
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sakshammittal.tidybyte.core.data.api.CleanupKind
import com.sakshammittal.tidybyte.core.media.api.MediaRepository
import com.sakshammittal.tidybyte.core.media.api.TrashedItem
import com.sakshammittal.tidybyte.core.media.delete.CleanupDeleteFlow
import com.sakshammittal.tidybyte.fakes.FakeAccessRepository
import com.sakshammittal.tidybyte.fakes.FakeCleanupLedger
import com.sakshammittal.tidybyte.fakes.FakeMediaMutations
import com.sakshammittal.tidybyte.fakes.FakeMediaRepository
import com.sakshammittal.tidybyte.fakes.mediaItem
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.shadows.ShadowLooper

/**
 * AND-50 (PRD §4.2): the list with its expiry, the selection, restore of exactly the selection (SAFE-20), a cancelled
 * dialog that restores nothing, and no permanent delete (SAFE-04).
 */
@RunWith(AndroidJUnit4::class)
class RecentlyDeletedTest {
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val now = 1_000_000L
    private val day = 86_400L
    private val one = mediaItem(1, "IMG_1.jpg", sizeBytes = 4_000_000)
    private val two = mediaItem(2, "IMG_2.jpg", sizeBytes = 6_000_000)
    private val three = mediaItem(3, "VID_3.mp4", "Movies/", "video/mp4", 80_000_000)
    private val trashed = listOf(
        TrashedItem(one, now + 3 * day),
        TrashedItem(two, now + 2 * 3_600),
        TrashedItem(three, null),
    )
    private val mutations = FakeMediaMutations()
    private val ledger = FakeCleanupLedger()

    @After
    fun tearDown() = appScope.cancel()

    private fun viewModel(
        handle: SavedStateHandle = SavedStateHandle(),
        trash: List<TrashedItem> = trashed,
        media: MediaRepository = FakeMediaRepository(trash.map { it.item }).apply { trashed = trash },
    ): RecentlyDeletedViewModel {
        val flow = CleanupDeleteFlow(media, FakeAccessRepository(), mutations, ledger)
        val vm = RecentlyDeletedViewModel(
            handle = handle,
            media = media,
            flow = flow,
            appScope = appScope,
            nowSec = { now },
        )
        appScope.launch { vm.state.collect {} }
        return vm
    }

    private fun RecentlyDeletedViewModel.await(condition: (RecentlyDeletedState) -> Boolean): RecentlyDeletedState {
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
    fun aFailedTrashReadCanBeRetriedWithoutLosingSelection() {
        val seed = FakeMediaRepository(trashed.map { it.item })
        var failed = true
        val media = object : MediaRepository by seed {
            override suspend fun trashed(): List<TrashedItem> {
                if (failed) error("MediaStore unavailable")
                return this@RecentlyDeletedTest.trashed
            }
        }
        val vm = viewModel(media = media)
        vm.await { it.readFailed && !it.loaded }
        failed = false
        vm.retry()
        vm.await { it.loaded && !it.readFailed && it.rows.size == 3 }
        vm.toggle(one.key)
        vm.await { one.key in it.selected }
        failed = true
        runBlocking { seed.emitChange() }
        vm.await { it.readFailed }
        vm.restoreSelected()
        failed = false
        vm.retry()
        assertEquals(setOf(one.key), vm.await { it.loaded }.selected)
        assertTrue(mutations.calls.isEmpty())
    }

    @Test
    fun rowsKeepTheOrderAndShowDaysLeft() {
        val state = viewModel().await { it.loaded }
        assertEquals(listOf(1L, 2L, 3L), state.rows.map { it.item.id })
        assertEquals(listOf(3, 1, null), state.rows.map { it.daysLeft })
        assertEquals(4_000_000L + 6_000_000L + 80_000_000L, state.totalBytes)
    }

    /** SAFE-19: a row with no size makes the total unknown, not a smaller number. */
    @Test
    fun aRowWithNoSizeMakesTheTotalUnknownSAFE19() {
        val state = viewModel(trash = trashed + TrashedItem(mediaItem(4, "IMG_4.jpg", sizeBytes = 0), null)).await { it.loaded }
        assertEquals(null, state.totalBytes)
    }

    /** The entry stays alive behind another tab: a trash elsewhere shows when the library changes. */
    @Test
    fun aLibraryChangeReadsTheTrashAgain() {
        val media = FakeMediaRepository(trashed.map { it.item }).apply { trashed = this@RecentlyDeletedTest.trashed.take(1) }
        val vm = viewModel(media = media)
        vm.await { it.loaded && it.rows.size == 1 }
        media.trashed = trashed
        runBlocking { media.emitChange() }
        assertEquals(3, vm.await { it.rows.size == 3 }.rows.size)
    }

    @Test
    fun restoreSendsExactlyTheSelectionAndRecordsItSAFE20() {
        val vm = viewModel()
        vm.await { it.loaded }
        vm.toggle(two.key)
        vm.await { it.selected == setOf(two.key) }
        vm.restoreSelected()
        vm.await { it.restored == 1 && !it.restoring }
        assertEquals(listOf<FakeMediaMutations.Call>(FakeMediaMutations.Call.Restore(setOf(two.key))), mutations.calls)
        // A restore writes its own negative row: the totals drop by the restored item.
        assertTrue(ledger.events.value.any { it.kind == CleanupKind.Restored && it.itemCount == -1 })
    }

    /** SAFE-20: a cancelled dialog restores nothing, keeps the selection and sends no ledger row. */
    @Test
    fun aCancelledDialogRestoresNothingSAFE20() {
        mutations.declined = true
        val vm = viewModel()
        vm.await { it.loaded }
        vm.toggle(one.key)
        vm.restoreSelected()
        vm.await { !it.restoring && it.restored == 0 && it.selected == setOf(one.key) }
        assertTrue(ledger.events.value.none { it.kind == CleanupKind.Restored })
    }

    /** SAFE-08: a later chunk cancelled or failed leaves the unrestored rows selected for a retry. */
    @Test
    fun aPartialRestoreKeepsTheUnrestoredRowsSelected() {
        mutations.affected = { it - three.key }
        val handle = SavedStateHandle()
        val vm = viewModel(handle)
        vm.await { it.loaded }
        vm.selectAll()
        vm.await { it.selected.size == 3 }
        vm.restoreSelected()
        val state = vm.await { it.restored == 2 && !it.restoring }
        assertEquals(setOf(three.key), state.selected)
        assertEquals(setOf(three.key), viewModel(handle).await { it.loaded }.selected)
    }

    /** SAFE-04: the ViewModel has no permanent delete, and the list is never sent to a delete path. */
    @Test
    fun noPermanentDeleteSAFE04() {
        val names = RecentlyDeletedViewModel::class.java.methods.map { it.name }
        assertTrue(names.none { it.contains("delete", ignoreCase = true) || it.contains("empty", ignoreCase = true) })
    }

    @Test
    fun selectAllAndClearAreTheSelection() {
        val vm = viewModel()
        vm.await { it.loaded }
        vm.selectAll()
        assertEquals(setOf(one.key, two.key, three.key), vm.await { it.selected.size == 3 }.selected)
        vm.clearSelection()
        assertEquals(emptySet<String>(), vm.await { it.selected.isEmpty() }.selected)
    }

    @Test
    fun selectionSurvivesARecreatedViewModel() {
        val handle = SavedStateHandle()
        val first = viewModel(handle)
        first.await { it.loaded }
        first.toggle(three.key)
        first.await { it.selected == setOf(three.key) }
        val recreated = viewModel(handle)
        assertEquals(setOf(three.key), recreated.await { it.loaded }.selected)
    }

    @Test
    fun largeSelectionUsesCompactSavedStateAndSurvivesRecreation() {
        val largeTrash = (1L..25_000L).map { TrashedItem(one.copy(id = it), null) }
        val handle = SavedStateHandle()
        val vm = viewModel(handle, largeTrash)
        vm.await { it.loaded }
        vm.selectAll()
        assertEquals(25_000, vm.await { it.selected.size == 25_000 }.selected.size)
        val saved = checkNotNull(handle.get<Bundle>("selected"))
        assertEquals(25_000, saved.getLongArray(one.volume)?.size)
        val parcel = Parcel.obtain()
        try {
            parcel.writeBundle(saved)
            assertTrue(parcel.dataSize() < 256 * 1024)
        } finally {
            parcel.recycle()
        }
        assertEquals(largeTrash.map { it.item.key }.toSet(), viewModel(handle, largeTrash).await { it.loaded }.selected)
    }

    @Test
    fun legacySelectionIsRestoredAndRewrittenCompactly() {
        val handle = SavedStateHandle(mapOf("selected" to arrayListOf(three.key)))
        assertEquals(setOf(three.key), viewModel(handle).await { it.loaded }.selected)
        assertEquals(1, handle.get<Bundle>("selected")?.getLongArray(three.volume)?.size)
    }

    @Test
    fun restoreWithNothingSelectedDoesNothing() {
        val vm = viewModel()
        vm.await { it.loaded }
        vm.restoreSelected()
        assertEquals(emptyList<FakeMediaMutations.Call>(), mutations.calls)
    }
}
