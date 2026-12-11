package com.sakshammittal.tidybyte.feature.cleanup.similar

import androidx.lifecycle.SavedStateHandle
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sakshammittal.tidybyte.core.data.api.CleanupKind
import com.sakshammittal.tidybyte.core.data.prefs.Preferences
import com.sakshammittal.tidybyte.core.media.api.AccessState
import com.sakshammittal.tidybyte.core.media.api.CleanupTool
import com.sakshammittal.tidybyte.core.media.api.MediaAccess
import com.sakshammittal.tidybyte.core.media.api.MediaItem
import com.sakshammittal.tidybyte.core.media.delete.CleanupDeleteFlow
import com.sakshammittal.tidybyte.fakes.FakeAccessRepository
import com.sakshammittal.tidybyte.fakes.FakeCleanupLedger
import com.sakshammittal.tidybyte.fakes.FakeMediaMutations
import com.sakshammittal.tidybyte.fakes.FakeMediaRepository
import com.sakshammittal.tidybyte.fakes.FakeScanRepository
import com.sakshammittal.tidybyte.fakes.FakeScanRun
import com.sakshammittal.tidybyte.fakes.mediaItem
import com.sakshammittal.tidybyte.fakes.testPreferences
import com.sakshammittal.tidybyte.feature.cleanup.common.GroupSort
import com.sakshammittal.tidybyte.feature.cleanup.common.MediaGroup
import com.sakshammittal.tidybyte.feature.cleanup.common.afterProcessDeath
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.sqrt
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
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
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith

/** AND-24: the Similar Photos scan (PRD §3.1, iOS `SimilarPhotosViewModel`) and its ViewModel. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class SimilarClusterTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val main = UnconfinedTestDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + main)
    private val prefsScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val analyses = mutableMapOf<String, SimilarAnalysis>()
    private val analyzed = mutableListOf<String>()
    private val scanner = SimilarScanner { item -> analyzed += item.key; analyses[item.key] }

    private val base = floatArrayOf(1f, 0f)
    private val sharp = PhotoQuality(300f, 0.5f)

    /** A unit vector whose cosine with [base] is [cos]. */
    private fun vector(cos: Float) = floatArrayOf(cos, sqrt(1f - cos * cos))

    /** A photo taken at [atMs] that analyzes to [vector] and [quality]. */
    private fun photo(id: Long, atMs: Long, vector: FloatArray = base, quality: PhotoQuality = sharp, favorite: Boolean = false) =
        mediaItem(id, dateTakenMs = atMs, isFavorite = favorite).also { analyses[it.key] = SimilarAnalysis(vector, quality) }

    private fun scan(items: List<MediaItem>, window: Double = 5.0, run: FakeScanRun<SimilarCheckpoint> = FakeScanRun()) =
        runBlocking { scanner.scan(run, window, items) }

    private fun SimilarResult.idSets() = groups.map { group -> group.group.items.map { it.id }.toSet() }.toSet()

    private fun best(vararg photos: Pair<MediaItem, PhotoQuality>) =
        selectBest(photos.map { it.first }, photos.associate { it.first.key to it.second })

    @Before
    fun setUp() = Dispatchers.setMain(main)

    @After
    fun tearDown() {
        scope.cancel()
        prefsScope.cancel()
        Dispatchers.resetMain()
    }

    // The scan

    /** Exactly the window apart joins the cluster; 1 ms more starts a new one. A cluster of one is no group. */
    @Test
    fun timeWindowEdges() {
        val a = photo(1, 0)
        val b = photo(2, 5_000)
        val c = photo(3, 10_001)
        assertEquals(listOf(listOf(a, b)), timeClusters(listOf(c, b, a), 5_000))
        assertEquals(setOf(setOf(1L, 2L)), scan(listOf(a, b, c)).idSets())
        assertEquals(setOf(setOf(1L, 2L, 3L)), scan(listOf(a, b, c), window = 6.0).idSets())
    }

    /** DUP-11: a long run of photos is cut into clusters of at most 60. */
    @Test
    fun clusterCapOf60() {
        val items = (1L..61).map { photo(it, it * 1_000) }
        assertEquals(listOf(60, 1), timeClusters(items, 5_000).map { it.size })
        assertEquals(listOf(60), scan(items).groups.map { it.group.items.size })
    }

    /** SP8: cosine 0.90 joins, below does not. Only the anchor is compared, and a photo that fails to decode is skipped. */
    @Test
    fun cosineEdgeAndSkippedPhotos() {
        assertTrue(isSimilar(0.90f))
        assertFalse(isSimilar(0.8999f))
        val a = photo(1, 0)
        val b = photo(2, 1_000, vector(0.91f))
        // Close to b, but 0.89 from the anchor.
        val c = photo(3, 2_000, vector(0.89f))
        val unreadable = mediaItem(40, dateTakenMs = 3_000)
        val result = scan(listOf(a, b, c, unreadable))
        assertEquals(setOf(setOf(1L, 2L)), result.idSets())
        assertEquals(1, result.skipped)
    }

    /** PRD §3.1 weights 0.35 / 0.25 / 0.20 / 0.10 / 0.10, and the reason each winner shows. */
    @Test
    fun bestPhotoWeightsAndReasons() {
        val older = mediaItem(1, dateTakenMs = 1_000)
        val newer = mediaItem(2, dateTakenMs = 2_000)
        assertEquals(older to BestReason.Sharpest, best(older to sharp, newer to PhotoQuality(30f, 0.5f)))
        // Too dark: the exposure score takes the 0.4 penalty.
        assertEquals(older to BestReason.BestExposed, best(older to sharp, newer to PhotoQuality(300f, 0.1f)))
        assertEquals(older to BestReason.HighestResolution, best(older to sharp, newer.copy(width = 1000) to sharp))
        assertEquals(newer to BestReason.MostRecent, best(older to sharp, newer to sharp))
        val favorite = mediaItem(3, dateTakenMs = 3_000, isFavorite = true)
        assertEquals(favorite to BestReason.Favorite, best(older to sharp, favorite to sharp))
        // The winner leads on the sum (0.79 against 0.75) but on no single signal.
        val first = mediaItem(4, dateTakenMs = 1_000)
        val middle = mediaItem(5, dateTakenMs = 2_000)
        val last = mediaItem(6, dateTakenMs = 3_000)
        assertEquals(
            middle to BestReason.BestOverall,
            best(first to PhotoQuality(90f, 0.5f), middle to PhotoQuality(270f, 0.45f), last to PhotoQuality(300f, 0.2f)),
        )
        // With no quality, sharpness and exposure score 0.5 for both, and recency decides.
        assertEquals(newer to BestReason.MostRecent, selectBest(listOf(older, newer), emptyMap()))
    }

    /** Within 0.02 of the top score is a tie that the keeper ladder breaks (here: the newer photo). */
    @Test
    fun tieWithin002GoesToTheKeeperLadder() {
        val older = mediaItem(1, dateTakenMs = 1_000)
        val newer = mediaItem(2, dateTakenMs = 2_000)
        // 0.80 against 0.785: a tie.
        assertEquals(newer, best(older to sharp, newer to PhotoQuality(201.4f, 0.5f)).first)
        // 0.80 against 0.77: the top score keeps.
        assertEquals(older, best(older to sharp, newer to PhotoQuality(188.6f, 0.5f)).first)
    }

    @Test
    fun checkpointAfterEachClusterAndResume() {
        val items = listOf(0L, 1, 100, 101, 200, 201).mapIndexed { index, seconds -> photo(index + 1L, seconds * 1_000) }
        val full = scan(items)
        assertEquals(3, full.groups.size)

        val stopped = FakeScanRun<SimilarCheckpoint>(stopAfter = 2)
        runCatching { scan(items, run = stopped) }.also { assertTrue(it.exceptionOrNull() is CancellationException) }
        assertEquals(listOf(1, 2), stopped.checkpoints.map { it.cluster })

        analyzed.clear()
        val resumed = scan(items, run = FakeScanRun(resumeFrom = stopped.checkpoints.last()))
        assertEquals(items.drop(4).map { it.key }, analyzed)
        assertEquals(full, resumed)
    }

    /** Generation expiry: a checkpoint of another library (an edit) or another window is not resumed. */
    @Test
    fun checkpointExpiresOnALibraryOrWindowChange() {
        val items = listOf(0L, 1, 100, 101).mapIndexed { index, seconds -> photo(index + 1L, seconds * 1_000) }
        val stopped = FakeScanRun<SimilarCheckpoint>(stopAfter = 1)
        runCatching { scan(items, run = stopped) }
        val checkpoint = stopped.checkpoints.single()

        analyzed.clear()
        scan(items.map { if (it.id == 1L) it.copy(generationModified = 9) else it }, run = FakeScanRun(resumeFrom = checkpoint))
        assertEquals(4, analyzed.size)

        analyzed.clear()
        scan(items, window = 6.0, run = FakeScanRun(resumeFrom = checkpoint))
        assertEquals(4, analyzed.size)

        analyzed.clear()
        scan(items, run = FakeScanRun(resumeFrom = checkpoint))
        assertEquals(2, analyzed.size)
    }

    // The ViewModel

    private var now = 0L
    private val scans = FakeScanRepository(scope) { ++now }
    private val access = FakeAccessRepository()
    private val mutations = FakeMediaMutations()
    private val ledger = FakeCleanupLedger()
    private val preferences: Preferences by lazy { testPreferences(tmp.root, prefsScope) }

    /** Near pair 1-2 (2 is blurry, so 1 keeps), and a run 3-5 (4 is a favorite and keeps). */
    private val library = listOf(
        photo(1, 0),
        photo(2, 1_000, quality = PhotoQuality(30f, 0.5f)),
        photo(3, 100_000),
        photo(4, 101_000, favorite = true),
        photo(5, 102_000),
    )
    private val media = FakeMediaRepository(library)
    private val flow = CleanupDeleteFlow(media, access, mutations, ledger)

    private fun viewModel(handle: SavedStateHandle = SavedStateHandle(), with: SimilarScanner = scanner) =
        SimilarViewModel(handle, scans, media, access, flow, scope, preferences, with)

    private fun scanned(handle: SavedStateHandle = SavedStateHandle()) = viewModel(handle).apply { scan() }

    private fun key(id: Long) = mediaItem(id).key

    private fun SimilarViewModel.group(id: Long): MediaGroup = groups.first { group -> group.items.any { it.id == id } }

    @Test
    fun aFreshScanIsUnmarkedAndShowsTheReasons() {
        val vm = scanned()
        assertEquals(setOf(setOf(key(1), key(2)), setOf(key(3), key(4), key(5))), vm.groups.map { it.keys.toSet() }.toSet())
        assertTrue(vm.groupState.selection.keys.isEmpty())
        assertTrue(vm.selected.isEmpty())
        assertEquals(key(1), vm.group(1).keeperKey)
        assertEquals(BestReason.Sharpest, vm.reason(vm.group(1)))
        assertEquals(key(4), vm.group(3).keeperKey)
        assertEquals(BestReason.Favorite, vm.reason(vm.group(3)))
        // The badge counts every photo but the keepers.
        assertEquals(3, scans.counts.value[CleanupTool.Similar])
        // The pager's bars read the measured quality.
        assertEquals(0.9f, vm.quality(mediaItem(2))!!.blurScore, 1e-4f)
    }

    /** SAFE-05 and SAFE-06: Select All marks the suggestion only, never a favorite and never a keeper. */
    @Test
    fun safe05_safe06_selectSuggestedSkipsFavoritesAndKeepers() {
        // 4 is a favorite and keeps. Make 5 the keeper, so the favorite is an extra.
        val vm = scanned()
        vm.groupState.pick(vm.group(5), mediaItem(5))
        assertEquals(BestReason.YourChoice, vm.reason(vm.group(5)))
        vm.selectSuggested()
        assertEquals(setOf(key(2), key(3)), vm.groupState.selection.keys)
        assertTrue(vm.allSuggestedSelected)
        // A tap on the keeper does nothing; the group's Select can mark the favorite.
        vm.toggle(vm.group(5), mediaItem(5))
        assertFalse(key(5) in vm.groupState.selection)
        vm.toggleGroup(vm.group(5))
        assertTrue(key(4) in vm.groupState.selection)
        vm.deleteGroup(vm.group(5))
        assertEquals(setOf(key(3), key(4)), vm.delete.pending!!.map { it.key }.toSet())
        vm.delete.cancel()
        vm.deselectAll()
        assertTrue(vm.groupState.selection.keys.isEmpty())
        assertTrue(mutations.calls.isEmpty())
    }

    @Test
    fun cancelStopsTheScanAndSavesNothing() {
        val hold = CompletableDeferred<SimilarAnalysis?>()
        val vm = viewModel(with = SimilarScanner { hold.await() })
        vm.scan()
        assertTrue(CleanupTool.Similar in scans.progress.value)
        vm.cancel()
        assertTrue(scans.progress.value.isEmpty())
        assertTrue(vm.groups.isEmpty())
        assertTrue(scans.errors.value.isEmpty())
    }

    /** A library change expires the scan count. A keeper deleted elsewhere is picked again by the score, with its reason. */
    @Test
    fun aLibraryChangeExpiresTheCountAndRepicksAGoneKeeper() = runBlocking {
        val vm = scanned()
        scans.libraryChanged()
        assertNull(scans.counts.value[CleanupTool.Similar])

        media.emitChange(removedKeys = setOf(key(4)))
        assertEquals(setOf(key(3), key(5)), vm.group(3).keys.toSet())
        assertEquals(key(5), vm.group(3).keeperKey)
        assertEquals(BestReason.MostRecent, vm.reason(vm.group(3)))
        media.emitChange(removedKeys = setOf(key(1)))
        assertEquals(1, vm.groups.size)
    }

    /** SAFE-17: under partial access a missing key is not a deleted key. */
    @Test
    fun safe17_partialAccessDoesNotPrune() = runBlocking {
        val vm = scanned()
        access.current.value = AccessState(MediaAccess.Partial, canManageMedia = false, canNotify = false)
        media.emitChange(removedKeys = setOf(key(2)))
        assertTrue(key(2) in vm.group(1).keys)
    }

    /** The ledger credits the trashed photos under Similar; Restore brings them back. */
    @Test
    fun deleteCreditsTheLedgerAndRestores() {
        val vm = scanned()
        vm.toggle(vm.group(1), mediaItem(2))
        vm.deleteSelected()
        vm.delete.confirm()
        assertEquals(listOf(FakeMediaMutations.Call.Trash(setOf(key(2)))), mutations.calls.toList())
        assertEquals(listOf(Triple(CleanupKind.Similar, 1, 1_000_000L)), ledger.events.value.map { Triple(it.kind, it.itemCount, it.freedBytes) })
        assertEquals(1, vm.groups.size)
        assertEquals(2, scans.counts.value[CleanupTool.Similar])
        vm.delete.restore(vm.delete.outcome!!.notice!!)
        assertEquals(2, vm.groups.size)
        assertEquals(3, scans.counts.value[CleanupTool.Similar])
    }

    /** A delete that empties the open group closes the pager, and Restore does not open it again. */
    @Test
    fun restoreDoesNotReopenAnEmptiedPager() {
        val vm = scanned()
        vm.open(vm.group(1))
        vm.deleteGroup(vm.group(1))
        vm.delete.confirm()
        assertNull(vm.openGroupId)
        vm.delete.restore(vm.delete.outcome!!.notice!!)
        assertEquals(2, vm.groups.size)
        assertNull(vm.openGroupId)
    }

    /** Waits until the setting and [vm] both hold [seconds]: the DataStore writes and emits on its own thread. */
    private fun settled(vm: SimilarViewModel, seconds: Double) {
        val end = System.currentTimeMillis() + 5_000
        while (vm.windowSeconds != seconds || runBlocking { preferences.settings.first().similarPhotoTimeWindow } != seconds) {
            check(System.currentTimeMillis() < end) { "The window $seconds was not saved" }
            Thread.sleep(5)
        }
    }

    /** The slider writes the setting; the next scan groups with the new window, and a new screen reads it. */
    @Test
    fun theWindowSettingDrivesTheScan() {
        media.library = listOf(photo(10, 0), photo(11, 3_000))
        val vm = viewModel()
        vm.setWindow(100.0)
        settled(vm, 60.0)
        vm.setWindow(1.0)
        settled(vm, 1.0)
        vm.scan()
        assertTrue(vm.groups.isEmpty())
        vm.setWindow(3.0)
        settled(vm, 3.0)
        vm.scan()
        assertEquals(1, vm.groups.size)
        settled(viewModel(), 3.0)
    }

    /** SAFE-13: a ViewModel rebuilt from the same SavedStateHandle (process death) keeps the marks, picks and sort. */
    @Test
    fun safe13_marksPicksAndSortSurviveRecreation() {
        val handle = SavedStateHandle()
        val first = scanned(handle)
        first.toggle(first.group(1), mediaItem(2))
        first.groupState.pick(first.group(3), mediaItem(3))
        first.chooseSort(GroupSort.MostItems)
        val second = viewModel(afterProcessDeath(handle))
        assertEquals(first.groupState.selection, second.groupState.selection)
        assertEquals(key(3), second.group(3).keeperKey)
        assertEquals(BestReason.YourChoice, second.reason(second.group(3)))
        assertEquals(GroupSort.MostItems, second.sort)
    }
}
