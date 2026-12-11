package com.sakshammittal.tidybyte.feature.cleanup.duplicates

import androidx.lifecycle.SavedStateHandle
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sakshammittal.tidybyte.core.analysis.image.cosineSimilarity
import com.sakshammittal.tidybyte.core.data.api.CleanupKind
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
import com.sakshammittal.tidybyte.feature.cleanup.common.MediaGroup
import com.sakshammittal.tidybyte.feature.cleanup.common.libraryDigest
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.sqrt
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.yield
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** AND-23: the duplicate scan (PRD §3.1, iOS `DuplicatesRegressionTests`) and the Duplicates ViewModel. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class DuplicateScanTest {
    private val main = UnconfinedTestDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + main)

    private val shas = mutableMapOf<String, String>()
    private val aHashes = mutableMapOf<String, Long>()
    private val vectors = mutableMapOf<String, FloatArray>()
    private val hashed = mutableListOf<String>()
    private val aHashed = mutableListOf<String>()
    private val embedded = mutableListOf<String>()
    private val scanner = DuplicateScanner(
        sha256 = { hashed += it.key; shas[it.key] },
        aHash = { aHashed += it.key; aHashes[it.key] },
        embedding = { embedded += it.key; vectors[it.key] },
    )

    private val base = floatArrayOf(1f, 0f)

    /** A unit vector whose cosine with [base] is [cos]. */
    private fun vector(cos: Float) = floatArrayOf(cos, sqrt(1f - cos * cos))

    private fun scan(type: DuplicateScanType, items: List<MediaItem>, run: FakeScanRun<DuplicateCheckpoint> = FakeScanRun()) =
        runBlocking { scanner.scan(run, type, items) }

    private fun keys(vararg ids: Long) = ids.map { mediaItem(it).key }

    private fun List<com.sakshammittal.tidybyte.feature.cleanup.common.SavedGroup>.keySets() = map { g -> g.items.map { it.key }.toSet() }.toSet()

    @Before
    fun setUp() = Dispatchers.setMain(main)

    @After
    fun tearDown() {
        scope.cancel()
        Dispatchers.resetMain()
    }

    // The scan

    @Test
    fun bucketsSplitBySizeAndKeepAnUnknownSizeWhole() {
        val a = mediaItem(1)
        val b = mediaItem(2)
        val otherSize = mediaItem(3, sizeBytes = 2_000_000)
        val unknown = mediaItem(4).copy(width = 100, height = 100, sizeBytes = 0)
        val known = mediaItem(5).copy(width = 100, height = 100, sizeBytes = 7)
        val png = mediaItem(6, mimeType = "image/png")
        val wider = mediaItem(7).copy(width = 5000)
        val candidates = exactCandidates(listOf(wider, png, known, otherSize, b, unknown, a))
        assertEquals(keys(1, 2, 4, 5), candidates.map { it.key })
    }

    @Test
    fun exactGroupsOnlyEqualHashesAndSkipsUnreadable() {
        val items = (1L..4).map { mediaItem(it, mimeType = if (it == 4L) "video/mp4" else "image/jpeg") } + mediaItem(5, mimeType = "video/mp4")
        shas += mapOf(items[0].key to "a", items[1].key to "a", items[2].key to "b", items[3].key to "v")
        val result = scan(DuplicateScanType.Exact, items)
        assertEquals(setOf(keys(1, 2).toSet()), result.exact.keySets())
        // The newer copy keeps the group (keeper ladder).
        assertEquals(mediaItem(2).key, result.exact.single().keeperKey)
        // Item 5 has no hash (unreadable): skipped, and two unreadable items never form a group.
        assertEquals(1, result.skipped)
        assertTrue(result.visual.isEmpty())
    }

    @Test
    fun aHashPrefilterComparesOnlyPairsWithin12Bits() {
        val items = (1L..3).map { mediaItem(it) }
        val first = 0xFFL
        aHashes += mapOf(
            items[0].key to first,
            items[1].key to (first xor 0xFFF000L),
            items[2].key to (first xor (0x1FFFL shl 40)),
        )
        items.forEach { vectors[it.key] = base }
        val result = scan(DuplicateScanType.Visual, items)
        assertEquals(setOf(keys(1, 2).toSet()), result.visual.keySets())
        assertFalse("13 bits apart: never embedded", items[2].key in embedded)
    }

    @Test
    fun visualResumePreservesGreedyNonTransitiveGroupingAndAnchorOrder() {
        val items = (1L..5).map { mediaItem(it) }
        items.take(3).forEach { aHashes[it.key] = -1L }
        items.drop(3).forEach { aHashes[it.key] = 1L }
        vectors[items[0].key] = base
        vectors[items[1].key] = vector(0.97f)
        vectors[items[2].key] = vector(0.89f)
        items.drop(3).forEach { vectors[it.key] = base }
        assertTrue(isNearDuplicate(cosineSimilarity(vectors.getValue(items[1].key), vectors.getValue(items[2].key))))

        val full = scan(DuplicateScanType.Visual, items.reversed())
        assertEquals(setOf(keys(1, 2).toSet(), keys(4, 5).toSet()), full.visual.keySets())
        val checkpoint = DuplicateCheckpoint(
            DuplicateScanType.Visual,
            libraryDigest(items),
            visual = VisualProgress(items.size, aHashes.toMap(), anchor = 1, groups = listOf(keys(1, 2))),
        )
        assertEquals(full, scan(DuplicateScanType.Visual, items.reversed(), FakeScanRun(resumeFrom = checkpoint)))
    }

    @Test
    fun denseIdenticalHashesDoNotRevisitGroupedAnchors() {
        val items = (1L..5_000).map { mediaItem(it) }
        items.forEach {
            aHashes[it.key] = -1L
            vectors[it.key] = base
        }

        val result = scan(DuplicateScanType.Visual, items.reversed())

        assertEquals(items.map { it.key }.sorted(), result.visual.single().items.map { it.key })
        assertEquals(items.size, embedded.size)
        assertEquals(items.size, embedded.toSet().size)
    }

    @Test
    fun embedderThresholdEdgeAndFailedReads() {
        assertTrue(isNearDuplicate(0.94f))
        assertFalse(isNearDuplicate(0.9399f))
        val items = (1L..5).map { mediaItem(it) }
        items.forEach { aHashes[it.key] = 0xF0F0L }
        aHashes.remove(items[4].key)
        vectors += mapOf(items[0].key to base, items[1].key to vector(0.95f), items[2].key to vector(0.93f))
        val result = scan(DuplicateScanType.Visual, items)
        // 0.95 joins, 0.93 does not, no embedding (4) is no match and is skipped, and no aHash (5) is skipped, never a pair
        // with everything.
        assertEquals(setOf(keys(1, 2).toSet()), result.visual.keySets())
        assertEquals(2, result.skipped)
        assertFalse(items[4].key in embedded)
    }

    /** No embedder (LiteRT failed to load): no visual group, and the photos it could not check count as skipped. */
    @Test
    fun noEmbedderFindsNoVisualGroupsAndCountsThePhotosAsSkipped() {
        val items = (1L..250).map { mediaItem(it) }
        items.forEach { aHashes[it.key] = -1L }
        val result = scan(DuplicateScanType.Visual, items)
        assertTrue(result.visual.isEmpty())
        // Every photo but the last was asked for an embedding; the last has no later neighbour to anchor.
        assertEquals(items.size - 1, result.skipped)

        // A resume from a checkpoint inside the anchor loop reports the same count.
        val stopped = FakeScanRun<DuplicateCheckpoint>(stopAfter = 4)
        runCatching { scan(DuplicateScanType.Visual, items, stopped) }
        val last = stopped.checkpoints.last().visual!!
        assertEquals(200, last.anchor)
        assertEquals(result, scan(DuplicateScanType.Visual, items, FakeScanRun(resumeFrom = stopped.checkpoints.last())))
    }

    /** DUP-07: "All" keeps exact groups whole and drops what they claim from visual groups. */
    @Test
    fun allDropsVisualGroupsThatRepeatAnExactGroup() {
        val items = (1L..6).map { mediaItem(it) }
        items.forEach { shas[it.key] = "h${it.id}" }
        shas[items[2].key] = "x"
        shas[items[3].key] = "x"
        (0..3).forEach { aHashes[items[it].key] = 0xFFL }
        (4..5).forEach { aHashes[items[it].key] = -0x100000000L }
        items.forEach { vectors[it.key] = base }

        val visual = scan(DuplicateScanType.Visual, items)
        assertEquals(setOf(keys(1, 2, 3, 4).toSet(), keys(5, 6).toSet()), visual.visual.keySets())

        val all = scan(DuplicateScanType.All, items)
        assertEquals(setOf(keys(3, 4).toSet()), all.exact.keySets())
        assertEquals(setOf(keys(1, 2).toSet(), keys(5, 6).toSet()), all.visual.keySets())
        // The visual keeper (4, the newest) went to the exact group: the ladder picks again among 1 and 2.
        assertEquals(mediaItem(2).key, all.visual.first { g -> g.items.any { it.id == 1L } }.keeperKey)
    }

    @Test
    fun exactCheckpointEvery10ItemsAndResume() {
        val items = (1L..25).map { mediaItem(it) }
        items.forEach { shas[it.key] = "h${it.id % 5}" }
        val full = scan(DuplicateScanType.Exact, items)

        hashed.clear()
        val stopped = FakeScanRun<DuplicateCheckpoint>(stopAfter = 2)
        runCatching { scan(DuplicateScanType.Exact, items, stopped) }.also { assertTrue(it.exceptionOrNull() is CancellationException) }
        assertEquals(listOf(10, 20), stopped.checkpoints.map { it.exact!!.next })

        hashed.clear()
        val resumed = scan(DuplicateScanType.Exact, items, FakeScanRun(resumeFrom = stopped.checkpoints.last()))
        val candidates = exactCandidates(items).map { it.key }
        assertEquals(candidates.drop(20), hashed)
        assertEquals(full, resumed)
    }

    /** Up to 4 photos are decoded for the aHash at once; the groups are the same as one at a time. */
    @Test
    fun hashesPhotosInParallel() {
        val items = (1L..30).map { mediaItem(it) }
        items.forEach { aHashes[it.key] = if (it.id % 2 == 0L) 0xFFL else -0x100000000L; vectors[it.key] = base }
        var inFlight = 0
        var most = 0
        val parallel = DuplicateScanner(
            sha256 = { null },
            aHash = { item ->
                most = maxOf(most, ++inFlight)
                yield()
                inFlight--
                aHashes[item.key]
            },
            embedding = { vectors[it.key] },
        )
        val result = runBlocking { parallel.scan(FakeScanRun(), DuplicateScanType.Visual, items) }
        assertEquals(4, most)
        assertEquals(scan(DuplicateScanType.Visual, items).visual.keySets(), result.visual.keySets())
    }

    @Test
    fun visualResumesAfterTheHashedPhotos() {
        val items = (1L..250).map { mediaItem(it) }
        val random = java.util.Random(7)
        items.forEach { aHashes[it.key] = random.nextLong() or 1L }
        val stopped = FakeScanRun<DuplicateCheckpoint>(stopAfter = 1)
        runCatching { scan(DuplicateScanType.Visual, items, stopped) }
        assertEquals(100, stopped.checkpoints.single().visual!!.hashed)
        aHashed.clear()
        scan(DuplicateScanType.Visual, items, FakeScanRun(resumeFrom = stopped.checkpoints.single()))
        assertEquals(150, aHashed.size)
    }

    /** Generation expiry: a checkpoint from another library (an add, a delete or an edit) or another type is not resumed. */
    @Test
    fun checkpointExpiresOnALibraryChange() {
        val items = (1L..25).map { mediaItem(it) }
        items.forEach { shas[it.key] = "h${it.id % 5}" }
        val stopped = FakeScanRun<DuplicateCheckpoint>(stopAfter = 1)
        runCatching { scan(DuplicateScanType.Exact, items, stopped) }
        val checkpoint = stopped.checkpoints.single()

        hashed.clear()
        val edited = items.map { if (it.id == 7L) it.copy(generationModified = 99) else it }
        scan(DuplicateScanType.Exact, edited, FakeScanRun(resumeFrom = checkpoint))
        assertEquals(25, hashed.size)

        hashed.clear()
        scan(DuplicateScanType.Exact, items.drop(1), FakeScanRun(resumeFrom = checkpoint))
        assertEquals(24, hashed.size)

        hashed.clear()
        scan(DuplicateScanType.All, items, FakeScanRun(resumeFrom = checkpoint))
        assertEquals(25, hashed.size)
    }

    // The ViewModel

    private var now = 0L
    private val scans = FakeScanRepository(scope) { ++now }
    private val access = FakeAccessRepository()
    private val mutations = FakeMediaMutations()
    private val ledger = FakeCleanupLedger()

    /** Exact copies 1-4 (3 and 4 favorites, so 4 keeps), and a visual pair 5-6. */
    private val library = (1L..6).map { mediaItem(it, isFavorite = it == 3L || it == 4L) }
    private val media = FakeMediaRepository(library)
    private val flow = CleanupDeleteFlow(media, access, mutations, ledger)

    private fun viewModel(handle: SavedStateHandle = SavedStateHandle(), with: DuplicateScanner = scanner) =
        DuplicatesViewModel(handle, scans, media, access, flow, scope, with)

    private fun seedLibrary() {
        (0..3).forEach { shas[library[it].key] = "x" }
        shas[library[4].key] = "e"
        shas[library[5].key] = "f"
        (0..3).forEach { aHashes[library[it].key] = 0xFFL }
        (4..5).forEach { aHashes[library[it].key] = -0x100000000L }
        library.forEach { vectors[it.key] = base }
    }

    private fun scanned(handle: SavedStateHandle = SavedStateHandle()): DuplicatesViewModel {
        seedLibrary()
        return viewModel(handle).apply {
            chooseType(DuplicateScanType.All)
            scan()
        }
    }

    private val DuplicatesViewModel.exact: MediaGroup get() = groups.first { it.id in exactIds }
    private val DuplicatesViewModel.visual: MediaGroup get() = groups.first { it.id !in exactIds }

    /** PRD §3.1, SAFE-05: exact copies start marked, never a favorite; visual groups start unmarked. */
    @Test
    fun safe05_exactSelectedVisualUnselectedFavoritesNeverSuggested() {
        val vm = scanned()
        assertEquals(keys(1, 2, 3, 4).toSet(), vm.exact.keys.toSet())
        assertEquals(mediaItem(4).key, vm.exact.keeperKey)
        assertEquals(keys(1, 2).toSet(), vm.groupState.selection.keys)
        assertEquals(keys(5, 6).toSet(), vm.visual.keys.toSet())
        assertEquals(keys(1, 2), vm.selected.map { it.key })
    }

    /** SAFE-05: a copy favorited after the scan is not marked when the tool opens again, nor kept marked when it changes. */
    @Test
    fun safe05_aCopyFavoritedAfterTheScanIsNotMarked() = runBlocking {
        val vm = scanned()
        media.library = media.library.map { if (it.id == 2L) it.copy(isFavorite = true) else it }
        assertEquals(keys(1).toSet(), viewModel().groupState.selection.keys)
        media.emitChange(changedKeys = setOf(mediaItem(2).key))
        assertEquals(keys(1).toSet(), vm.groupState.selection.keys)
        assertTrue(vm.exact.items.first { it.id == 2L }.isFavorite)
    }

    /** SAFE-06: the keeper is never marked or sent, by a tap, Select, Select All, Keep as Best or the group delete. */
    @Test
    fun safe06_theKeeperIsNeverSelected() {
        val vm = scanned()
        val exact = vm.exact
        val keeper = exact.keeper!!
        vm.toggle(exact, keeper)
        assertFalse(keeper.key in vm.groupState.selection)
        vm.selectAll()
        assertEquals(keys(1, 2, 3, 5).toSet(), vm.groupState.selection.keys)
        vm.groupState.pick(exact, mediaItem(1))
        assertEquals(mediaItem(1).key, vm.exact.keeperKey)
        assertFalse(mediaItem(1).key in vm.groupState.selection)
        assertFalse(vm.selected.any { it.key == mediaItem(1).key })
        vm.deleteGroup(vm.exact)
        assertEquals(keys(2, 3, 4).toSet(), vm.delete.pending!!.map { it.key }.toSet())
        vm.delete.cancel()
        assertTrue(mutations.calls.isEmpty())
    }

    @Test
    fun cancelStopsTheScanAndSavesNothing() {
        val hold = CompletableDeferred<String?>()
        seedLibrary()
        val vm = viewModel(with = DuplicateScanner({ hold.await() }, { null }, { null }))
        vm.scan()
        assertTrue(CleanupTool.Duplicates in scans.progress.value)
        vm.cancel()
        assertTrue(scans.progress.value.isEmpty())
        assertTrue(vm.groups.isEmpty())
        assertTrue(scans.errors.value.isEmpty())
    }

    /** Generation expiry: the scan's count expires on a library change, and items deleted elsewhere leave their groups. */
    @Test
    fun aLibraryChangeExpiresTheCountAndPrunesGoneItems() = runBlocking {
        val vm = scanned()
        assertEquals(4, scans.counts.value[CleanupTool.Duplicates])
        scans.libraryChanged()
        assertNull(scans.counts.value[CleanupTool.Duplicates])

        media.emitChange(removedKeys = setOf(mediaItem(1).key))
        assertEquals(keys(2, 3, 4).toSet(), vm.exact.keys.toSet())
        assertEquals(keys(2).toSet(), vm.groupState.selection.keys intersect vm.exact.keys.toSet())
        media.emitChange(removedKeys = setOf(mediaItem(6).key))
        assertEquals(1, vm.groups.size)
    }

    /** SAFE-17: under partial access a missing key is not a deleted key. */
    @Test
    fun safe17_partialAccessDoesNotPrune() = runBlocking {
        val vm = scanned()
        access.current.value = AccessState(MediaAccess.Partial, canManageMedia = false, canNotify = false)
        media.emitChange(removedKeys = setOf(mediaItem(1).key))
        assertTrue(mediaItem(1).key in vm.exact.keys)
    }

    /** The ledger credits the trashed copies; a copy changed after the scan is dropped, not trashed; Restore brings them back. */
    @Test
    fun deleteCreditsTheLedgerDropsChangedItemsAndRestores() {
        val vm = scanned()
        media.library = media.library.map { if (it.id == 1L) it.copy(sizeBytes = 5) else it }
        vm.deleteSelected()
        assertTrue(mutations.calls.isEmpty())
        vm.delete.confirm()
        assertEquals(listOf(FakeMediaMutations.Call.Trash(keys(2).toSet())), mutations.calls.toList())
        assertEquals(listOf(Triple(CleanupKind.Duplicates, 1, 1_000_000L)), ledger.events.value.map { Triple(it.kind, it.itemCount, it.freedBytes) })
        assertEquals(keys(3, 4).toSet(), vm.exact.keys.toSet())
        assertTrue(vm.groupState.selection.keys.isEmpty())
        assertEquals(2, scans.counts.value[CleanupTool.Duplicates])
        vm.delete.restore(vm.delete.outcome!!.notice!!)
        assertTrue(mediaItem(2).key in vm.exact.keys)
        assertEquals(3, scans.counts.value[CleanupTool.Duplicates])
    }

    /** A delete that empties the open group closes the pager, and Restore does not open it again. */
    @Test
    fun restoreDoesNotReopenAnEmptiedPager() {
        val vm = scanned()
        vm.open(vm.visual)
        vm.deleteGroup(vm.visual)
        vm.delete.confirm()
        assertNull(vm.openGroupId)
        vm.delete.restore(vm.delete.outcome!!.notice!!)
        assertEquals(2, vm.groups.size)
        assertNull(vm.openGroupId)
    }

    /** SAFE-13: a ViewModel rebuilt from the same SavedStateHandle (process death) keeps the marks, picks and type. */
    @Test
    fun safe13_marksPicksAndTypeSurviveRecreation() {
        val handle = SavedStateHandle()
        val first = scanned(handle)
        first.toggle(first.visual, mediaItem(5))
        first.groupState.pick(first.exact, mediaItem(2))
        val marks = first.groupState.selection
        val second = viewModel(handle)
        assertEquals(DuplicateScanType.All, second.scanType)
        assertEquals(marks, second.groupState.selection)
        assertEquals(mediaItem(2).key, second.exact.keeperKey)
    }
}
