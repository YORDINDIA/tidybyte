package com.sakshammittal.tidybyte.feature.cleanup.textphotos

import androidx.lifecycle.SavedStateHandle
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sakshammittal.tidybyte.core.analysis.api.TextAmount
import com.sakshammittal.tidybyte.core.media.api.AccessState
import com.sakshammittal.tidybyte.core.media.api.CleanupTool
import com.sakshammittal.tidybyte.core.media.api.MediaAccess
import com.sakshammittal.tidybyte.core.media.delete.CleanupDeleteFlow
import com.sakshammittal.tidybyte.fakes.FakeAccessRepository
import com.sakshammittal.tidybyte.fakes.FakeCleanupLedger
import com.sakshammittal.tidybyte.fakes.FakeMediaMutations
import com.sakshammittal.tidybyte.fakes.FakeMediaRepository
import com.sakshammittal.tidybyte.fakes.FakeScanRepository
import com.sakshammittal.tidybyte.fakes.mediaItem
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** AND-30: the Text Photos ViewModel over its saved result. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class TextPhotosViewModelTest {
    private val main = UnconfinedTestDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + main)
    private var tick = 0L
    private val scans = FakeScanRepository(scope) { ++tick }
    private val access = FakeAccessRepository()
    private val scannedAt = ZonedDateTime.of(2026, 3, 31, 10, 0, 0, 0, ZoneId.systemDefault()).toInstant().toEpochMilli()

    /** Three text photos two months old. */
    private val library = (1L..3).map { mediaItem(it, dateTakenMs = scannedAt - 60L * 24 * 3600 * 1000) }
    private val media = FakeMediaRepository(library)
    private val flow = CleanupDeleteFlow(media, access, FakeMediaMutations(), FakeCleanupLedger())

    private fun scanned(handle: SavedStateHandle = SavedStateHandle()) =
        TextPhotosViewModel(handle, scans, media, access, flow, scope, TextPhotoScanner { TextAmount(120, 6, 0.3f) }) { scannedAt }.apply { reload() }

    @Before
    fun setUp() = Dispatchers.setMain(main)

    @After
    fun tearDown() {
        scope.cancel()
        Dispatchers.resetMain()
    }

    /** A read the provider could not answer (a null cursor) does not empty the list or the count. */
    @Test
    fun anUnansweredReadKeepsTheList() = runBlocking {
        val vm = scanned()
        assertEquals(3, vm.visible.value!!.size)
        media.reconciliationUnavailable = true
        media.emitChange(removedKeys = library.map { it.key }.toSet())
        assertEquals(3, vm.visible.value!!.size)
        assertEquals(3, scans.counts.value[CleanupTool.TextPhotos])
    }

    /** New Scan goes back to the start screen without scanning (iOS `discardForNewScan`); the next scan clears it. */
    @Test
    fun newScanShowsTheStartScreenUntilTheNextScan() {
        val handle = SavedStateHandle()
        val vm = scanned(handle)
        val saves = tick
        vm.showNewScan()
        assertTrue(vm.newScan.value)
        assertEquals(saves, tick)
        assertTrue(TextPhotosViewModel(handle, scans, media, access, flow, scope, TextPhotoScanner { null }) { scannedAt }.newScan.value)
        vm.reload()
        assertFalse(vm.newScan.value)
        assertEquals(saves + 1, tick)
    }

    /**
     * A photo favorited since the scan leaves the list, also under partial access. A ViewModel rebuilt from the handle
     * prunes while it is built, and records the count of the saved age.
     */
    @Test
    fun aNewFavoriteLeavesAndARebuiltViewModelCountsTheSavedAge() {
        val handle = SavedStateHandle()
        scanned(handle).chooseAge(TextPhotoAge.TwoWeeks)
        access.current.value = AccessState(MediaAccess.Partial, canManageMedia = false, canNotify = false)
        media.library = media.library.map { if (it.id == 1L) it.copy(isFavorite = true) else it }
        val rebuilt = TextPhotosViewModel(handle, scans, media, access, flow, scope, TextPhotoScanner { null }) { scannedAt }
        assertEquals(listOf(2L, 3L), rebuilt.visible.value!!.map { it.id }.sorted())
        assertEquals(2, scans.counts.value[CleanupTool.TextPhotos])
    }
}
