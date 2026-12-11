package com.sakshammittal.tidybyte.feature.cleanup.bursts

import androidx.lifecycle.SavedStateHandle
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sakshammittal.tidybyte.R
import com.sakshammittal.tidybyte.core.media.api.CleanupTool
import com.sakshammittal.tidybyte.core.media.api.MediaItem
import com.sakshammittal.tidybyte.core.media.delete.CleanupDeleteFlow
import com.sakshammittal.tidybyte.fakes.FakeAccessRepository
import com.sakshammittal.tidybyte.fakes.FakeCleanupLedger
import com.sakshammittal.tidybyte.fakes.FakeMediaMutations
import com.sakshammittal.tidybyte.fakes.FakeMediaRepository
import com.sakshammittal.tidybyte.fakes.FakeScanRepository
import com.sakshammittal.tidybyte.fakes.FakeScanRun
import com.sakshammittal.tidybyte.fakes.mediaItem
import com.sakshammittal.tidybyte.feature.cleanup.common.MediaGroup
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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** AND-27: burst groups with the dHash confirm (PRD §1.3), the keeper and its copy, and Auto-Clean (PRD §3.1). */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class BurstGroupingToolTest {
    private val main = UnconfinedTestDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + main)

    private fun frame(id: Long, name: String, path: String, atMs: Long, favorite: Boolean = false) =
        mediaItem(id, displayName = name, relativePath = path, dateTakenMs = atMs, isFavorite = favorite)

    private val pixel = listOf(
        frame(1, "00000IMG_00000_BURST20240101120000123.jpg", "DCIM/Camera/", 1_000),
        frame(2, "00001IMG_00001_BURST20240101120000123_COVER.jpg", "DCIM/Camera/", 1_100),
        frame(3, "00002IMG_00002_BURST20240101120000123.jpg", "DCIM/Camera/", 1_200),
    )
    private val samsung = listOf(
        frame(4, "20240101_120500_001.jpg", "DCIM/Camera/", 300_000),
        frame(5, "20240101_120500_002.jpg", "DCIM/Camera/", 300_150, favorite = true),
    )
    private val rapid = (6L..8).map { frame(it, "IMG_10$it.jpg", "DCIM/Rapid/", 900_000 + (it - 6) * 300) }
    private val shaky = (9L..11).map { frame(it, "IMG_20$it.jpg", "DCIM/Other/", 900_000 + (it - 9) * 300) }
    private val single = frame(12, "IMG_3000.jpg", "DCIM/Camera/", 5_000_000)
    private val library = pixel + samsung + rapid + shaky + single

    private val dHashes = library.associate { it.key to 0x0F0FL }.toMutableMap<String, Long?>().apply {
        this[shaky[2].key] = 0x0F0FL xor 0x7FF000L
    }
    private val decoded = mutableListOf<String>()
    private val scanner = BurstScanner { decoded += it.key; dHashes[it.key] }

    private fun keys(items: List<MediaItem>) = items.map { it.key }

    @Before
    fun setUp() = Dispatchers.setMain(main)

    @After
    fun tearDown() {
        scope.cancel()
        Dispatchers.resetMain()
    }

    @Test
    fun dHashConfirmAcceptsAndRejectsRuns() {
        assertTrue(dHashConfirms(listOf(0L, 0x3FFL, 0x3FFL)))
        // 11 bits apart, a frame with no hash, and two frames each 10 from the first but 20 from each other.
        assertFalse(dHashConfirms(listOf(0L, 0x7FFL)))
        assertFalse(dHashConfirms(listOf(0L, null, 0L)))
        assertFalse(dHashConfirms(listOf(0L, 0x3FFL, 0x3FFL shl 20)))
    }

    @Test
    fun groupsComeFromNamesAndConfirmedRunsMostFramesFirst() {
        val result = runBlocking { scanner.scan(FakeScanRun(), library.shuffled(java.util.Random(3))) }
        val groups = result.groups.map { it.group() }
        assertEquals(listOf(keys(pixel), keys(rapid), keys(samsung)), groups.map { it.keys })
        // Only the frames of time runs are decoded; the shaky run fails its dHash check.
        assertEquals((keys(rapid) + keys(shaky)).toSet(), decoded.toSet())
        assertEquals(listOf(pixel[1].key), result.covers)
        assertEquals(pixel[1].key, groups[0].keeperKey)
        assertEquals(rapid[2].key, groups[1].keeperKey)
    }

    @Test
    fun keeperCopyNamesTheCamerasPick() {
        val covers = setOf(pixel[1].key)
        val group = MediaGroup("g", pixel, pixel[1].key)
        assertEquals(R.string.platform_kept_iphone_s_pick, keeperReason(group, covers, emptySet()))
        assertEquals(R.string.kept_your_choice, keeperReason(group, covers, setOf(pixel[1].key)))
        assertEquals(R.string.kept_favorite, keeperReason(MediaGroup("s", samsung, samsung[1].key), covers, emptySet()))
        assertEquals(R.string.kept_last_frame, keeperReason(MediaGroup("r", rapid, rapid[2].key), covers, emptySet()))
        val big = rapid[0].copy(width = 8000)
        assertEquals(R.string.kept_highest_resolution, keeperReason(MediaGroup("r", listOf(big) + rapid.drop(1), big.key), covers, emptySet()))
    }

    // The ViewModel

    private var now = 0L
    private val scans = FakeScanRepository(scope) { ++now }
    private val access = FakeAccessRepository()
    private val mutations = FakeMediaMutations()
    private val ledger = FakeCleanupLedger()
    private val media = FakeMediaRepository(library)
    private val flow = CleanupDeleteFlow(media, access, mutations, ledger)

    private fun viewModel(handle: SavedStateHandle = SavedStateHandle()) =
        BurstsViewModel(handle, scans, media, access, flow, scope, scanner).apply { scan() }

    private fun BurstsViewModel.group(first: MediaItem) = groups.first { first.key in it.keys }

    /** SAFE-05: every frame but the keeper starts marked, except a favorite. */
    @Test
    fun safe05_suggestionIsEveryFrameButTheKeeperNeverAFavorite() {
        val vm = viewModel()
        val expected = keys(listOf(pixel[0], pixel[2], samsung[0], rapid[0], rapid[1])).toSet()
        assertEquals(expected, vm.groupState.selection.keys)
        assertFalse(samsung[1].key in vm.autoClean.map { it.key })
    }

    /** Auto-Clean: untouched groups send the suggestion; a touched group sends only what the user left marked. */
    @Test
    fun autoCleanKeepsTouchedGroupChoicesAndReportsCollapsedBursts() {
        val vm = viewModel()
        vm.toggle(vm.group(pixel[0]), pixel[0])
        val sent = keys(listOf(pixel[2], samsung[0], rapid[0], rapid[1])).toSet()
        assertEquals(sent, vm.autoClean.map { it.key }.toSet())
        vm.autoCleanAll()
        vm.delete.confirm()
        assertEquals(listOf(FakeMediaMutations.Call.Trash(sent)), mutations.calls.toList())
        // Rapid and Samsung are down to one photo each; Pixel keeps the frame the user unmarked.
        assertEquals(2, vm.collapsed)
        assertEquals(listOf(keys(listOf(pixel[0], pixel[1]))), vm.groups.map { it.keys })
    }

    /**
     * LF-12 (iOS `LargeFilesBurstsRegressionTests.swift:89-124`): a new keeper leaves the marks, the old keeper is not
     * marked again, a frame the user unmarked stays unmarked, and a frame the user left marked stays marked.
     */
    @Test
    fun lf12_aNewKeeperKeepsTheUsersOtherChoices() {
        val vm = viewModel()
        assertEquals(pixel[1].key, vm.group(pixel[0]).keeperKey)
        vm.toggle(vm.group(pixel[0]), pixel[2])
        vm.setKeeper(vm.group(pixel[0]), pixel[0])
        assertEquals(pixel[0].key, vm.group(pixel[0]).keeperKey)
        assertTrue(keys(pixel).none { it in vm.groupState.selection })

        assertEquals(rapid[2].key, vm.group(rapid[0]).keeperKey)
        vm.setKeeper(vm.group(rapid[0]), rapid[1])
        assertEquals(setOf(rapid[0].key), keys(rapid).filter { it in vm.groupState.selection }.toSet())
    }

    /** LF-13 (iOS `LargeFilesBurstsRegressionTests.swift:249-252`): an empty library and one-frame bursts make no group. */
    @Test
    fun lf13_emptyAndOneFrameBurstBinsAreSkipped() {
        assertEquals(emptyList<Any>(), runBlocking { scanner.scan(FakeScanRun(), emptyList()) }.groups)
        assertEquals(emptyList<Any>(), runBlocking { scanner.scan(FakeScanRun(), listOf(pixel[0], samsung[0], rapid[0], single)) }.groups)
    }

    /** The collapse notice count clears at the Restore tap (before the frames are back) and at the start of a scan. */
    @Test
    fun restoreAndANewScanClearTheCollapseNotice() {
        val vm = viewModel()
        // Pixel, rapid and Samsung are each down to one photo.
        vm.autoCleanAll()
        vm.delete.confirm()
        assertEquals(3, vm.collapsed)
        vm.delete.restore(vm.delete.outcome!!.notice!!)
        assertEquals(0, vm.collapsed)

        vm.autoCleanAll()
        vm.delete.confirm()
        assertEquals(3, vm.collapsed)
        vm.scan()
        assertEquals(0, vm.collapsed)
    }

    /** A delete that empties the open burst closes the pager; Restore brings the count back and leaves the list showing. */
    @Test
    fun restoreRecordsTheCountAndDoesNotReopenAnEmptiedPager() {
        val vm = viewModel()
        assertEquals(5, scans.counts.value[CleanupTool.Bursts])
        vm.open(vm.group(rapid[0]))
        vm.autoCleanAll()
        vm.delete.confirm()
        assertNull(vm.openGroupId)
        assertEquals(0, scans.counts.value[CleanupTool.Bursts])
        vm.delete.restore(vm.delete.outcome!!.notice!!)
        assertEquals(5, scans.counts.value[CleanupTool.Bursts])
        assertNull(vm.openGroupId)
    }

    /** SAFE-06 and SAFE-13: the keeper is never sent; touched groups and marks survive recreation and a rescan. */
    @Test
    fun safe06_safe13_keeperNeverSentAndChoicesSurviveRecreationAndRescan() {
        val handle = SavedStateHandle()
        val first = viewModel(handle)
        first.setKeeper(first.group(pixel[0]), pixel[0])
        assertFalse(pixel[0].key in first.groupState.selection)
        assertFalse(first.autoClean.any { it.key == pixel[0].key })
        val second = BurstsViewModel(handle, scans, media, access, flow, scope, scanner)
        assertEquals(first.groupState.selection, second.groupState.selection)
        assertEquals(setOf(second.group(pixel[0]).id), second.touched)
        second.scan()
        assertEquals(pixel[0].key, second.group(pixel[0]).keeperKey)
        assertTrue(pixel[1].key !in second.groupState.selection)
        assertTrue(rapid[0].key in second.groupState.selection)
    }
}
