package com.sakshammittal.tidybyte.feature.cleanup.blurry

import androidx.lifecycle.SavedStateHandle
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sakshammittal.tidybyte.app.navigation.IdHandoff
import com.sakshammittal.tidybyte.core.analysis.image.Exposure
import com.sakshammittal.tidybyte.core.analysis.image.ImageQuality
import com.sakshammittal.tidybyte.core.data.api.CleanupKind
import com.sakshammittal.tidybyte.core.data.prefs.PrefKeys
import com.sakshammittal.tidybyte.core.data.prefs.Preferences
import com.sakshammittal.tidybyte.core.media.api.AccessState
import com.sakshammittal.tidybyte.core.media.api.BlurSensitivity
import com.sakshammittal.tidybyte.core.media.api.CleanupTool
import com.sakshammittal.tidybyte.core.media.api.MediaAccess
import com.sakshammittal.tidybyte.core.media.api.MediaItem
import com.sakshammittal.tidybyte.core.media.api.SwipeFilter
import com.sakshammittal.tidybyte.core.media.delete.CleanupDeleteFlow
import com.sakshammittal.tidybyte.fakes.FakeAccessRepository
import com.sakshammittal.tidybyte.fakes.FakeCleanupLedger
import com.sakshammittal.tidybyte.fakes.FakeMediaMutations
import com.sakshammittal.tidybyte.fakes.FakeMediaRepository
import com.sakshammittal.tidybyte.fakes.FakeScanRepository
import com.sakshammittal.tidybyte.fakes.FakeScanRun
import com.sakshammittal.tidybyte.fakes.mediaItem
import com.sakshammittal.tidybyte.fakes.testPreferences
import com.sakshammittal.tidybyte.feature.cleanup.common.ItemSort
import com.sakshammittal.tidybyte.feature.cleanup.common.SavedItem
import com.sakshammittal.tidybyte.feature.cleanup.common.afterProcessDeath
import com.sakshammittal.tidybyte.feature.cleanup.common.confirmDelete
import kotlin.coroutines.cancellation.CancellationException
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
import kotlinx.coroutines.yield
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith

/** AND-25: the Blurry scan (PRD §3.1, iOS `BlurryPhotosViewModel`) and its ViewModel. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class BlurryScanTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val main = UnconfinedTestDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + main)
    private val prefsScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Variance and mean luma by key; a missing key fails to decode. */
    private val measured = mutableMapOf<String, Pair<Float, Float>>()
    private val calls = mutableListOf<String>()
    private val scanner = BlurryScanner { item, sensitivity ->
        calls += item.key
        measured[item.key]?.let { (variance, luma) -> ImageQuality(variance, Exposure(luma, 0f, 0f), sensitivity) }
    }

    private fun photo(id: Long, variance: Float = 300f, luma: Float = 0.5f, name: String = "IMG_$id.jpg", path: String = "DCIM/Camera/") =
        mediaItem(id, displayName = name, relativePath = path).also { measured[it.key] = variance to luma }

    private fun scan(items: List<MediaItem>, sensitivity: BlurSensitivity = BlurSensitivity.Medium, run: FakeScanRun<BlurryCheckpoint> = FakeScanRun()) =
        runBlocking { scanner.scan(run, sensitivity, items) }

    private fun tabs(variance: Float, luma: Float = 0.5f, sensitivity: BlurSensitivity = BlurSensitivity.Medium) =
        BlurryPhoto(SavedItem.of(mediaItem(1)), variance, luma).tabs(sensitivity)

    @Before
    fun setUp() = Dispatchers.setMain(main)

    @After
    fun tearDown() {
        scope.cancel()
        prefsScope.cancel()
        Dispatchers.resetMain()
    }

    // The scan

    /** Blurry strictly below 40, 70 and 120; dark strictly below 0.12 mean luma; bright strictly above 0.88. */
    @Test
    fun sensitivityDarkAndBrightEdges() {
        assertEquals(setOf(BlurryTab.Blurry), tabs(39.9f, sensitivity = BlurSensitivity.Low))
        assertEquals(emptySet<BlurryTab>(), tabs(40f, sensitivity = BlurSensitivity.Low))
        assertEquals(setOf(BlurryTab.Blurry), tabs(69.9f))
        assertEquals(emptySet<BlurryTab>(), tabs(70f))
        assertEquals(setOf(BlurryTab.Blurry), tabs(119.9f, sensitivity = BlurSensitivity.High))
        assertEquals(emptySet<BlurryTab>(), tabs(120f, sensitivity = BlurSensitivity.High))
        assertEquals(setOf(BlurryTab.TooDark), tabs(300f, 0.1199f))
        assertEquals(emptySet<BlurryTab>(), tabs(300f, 0.12f))
        assertEquals(setOf(BlurryTab.Overexposed), tabs(300f, 0.8801f))
        assertEquals(emptySet<BlurryTab>(), tabs(300f, 0.88f))
        assertEquals(setOf(BlurryTab.Blurry, BlurryTab.TooDark), tabs(10f, 0.05f))

        // The same edges through the scan: only flagged photos are kept.
        val items = listOf(photo(1, 39.9f), photo(2, 40f), photo(3, luma = 0.1199f), photo(4, luma = 0.12f), photo(5, luma = 0.8801f), photo(6, luma = 0.88f))
        assertEquals(listOf(1L, 3L, 5L), scan(items, BlurSensitivity.Low).photos.map { it.item.id })
    }

    /** The bar: 1 - variance/300 on Blurry, darkness and brightness on the others. Display only. */
    @Test
    fun scoreBar() {
        val photo = BlurryPhoto(SavedItem.of(mediaItem(1)), 75f, 0.1f)
        assertEquals(0.75f, photo.score(BlurryTab.Blurry), 1e-6f)
        assertEquals(0.9f, photo.score(BlurryTab.TooDark), 1e-6f)
        assertEquals(0.1f, photo.score(BlurryTab.Overexposed), 1e-6f)
    }

    /** Screenshots are skipped and counted, never measured; a decode failure is sharp and counted; videos are not photos. */
    @Test
    fun screenshotsSkippedAndDecodeFailuresAreSharp() {
        val blurry = photo(1, 10f)
        val sharp = photo(2)
        val screenshot = photo(3, 10f, path = "Pictures/Screenshots/")
        val named = photo(4, 10f, name = "Screenshot_20260101.png", path = "Pictures/")
        // Ids above the class library (1-7), which is measured when the test class is built.
        val unreadable = mediaItem(50)
        val video = mediaItem(60, mimeType = "video/mp4")
        val result = scan(listOf(video, unreadable, named, screenshot, sharp, blurry))
        assertEquals(listOf(blurry.key), result.photos.map { it.item.key })
        assertEquals(2, result.screenshots)
        assertEquals(1, result.unreadable)
        assertEquals(setOf(blurry.key, sharp.key, unreadable.key), calls.toSet())
    }

    /** The result keeps the sensitivity it was scanned with. */
    @Test
    fun theResultKeepsItsSensitivity() {
        val items = listOf(photo(1, 100f))
        val high = scan(items, BlurSensitivity.High)
        assertEquals(BlurSensitivity.High, high.sensitivity)
        assertEquals(setOf(BlurryTab.Blurry), high.photos.single().tabs(high.sensitivity))
        assertTrue(scan(items, BlurSensitivity.Medium).photos.isEmpty())
    }

    /** A checkpoint every 100 photos and progress every 10; a resume measures only the rest and keeps the counts. */
    @Test
    fun checkpointEvery100AndResume() {
        val items = (1L..250).map { if (it % 50 == 0L) mediaItem(it) else photo(it, if (it % 3 == 0L) 10f else 300f) }
        val full = scan(items)
        assertEquals(5, full.unreadable)

        val stopped = FakeScanRun<BlurryCheckpoint>(stopAfter = 2)
        runCatching { scan(items, run = stopped) }.also { assertTrue(it.exceptionOrNull() is CancellationException) }
        assertEquals(listOf(100, 200), stopped.checkpoints.map { it.next })
        assertEquals(20, stopped.progress.size)
        // Key order is text order, so all 5 unreadable photos (50, 100, 150, 200, 250) sort into the first 200.
        assertEquals(5, stopped.checkpoints.last().unreadable)

        calls.clear()
        val resumed = scan(items, run = FakeScanRun(resumeFrom = stopped.checkpoints.last()))
        assertEquals(items.sortedBy { it.key }.drop(200).map { it.key }, calls)
        assertEquals(full, resumed)
    }

    /** Up to BLURRY_PARALLEL photos are measured at once; the result is the same as one at a time. */
    @Test
    fun measuresPhotosInParallel() {
        val items = (1L..30).map { photo(it, if (it % 3 == 0L) 10f else 300f) }
        var inFlight = 0
        var most = 0
        val parallel = BlurryScanner { item, sensitivity ->
            most = maxOf(most, ++inFlight)
            yield()
            inFlight--
            measured[item.key]?.let { (variance, luma) -> ImageQuality(variance, Exposure(luma, 0f, 0f), sensitivity) }
        }
        val result = runBlocking { parallel.scan(FakeScanRun(), BlurSensitivity.Medium, items) }
        assertEquals(BLURRY_PARALLEL, most)
        assertEquals(scan(items), result)
    }

    /** Generation expiry: a checkpoint of another library (an edit) or another sensitivity is not resumed. */
    @Test
    fun checkpointExpiresOnALibraryOrSensitivityChange() {
        val items = (1L..150).map { photo(it) }
        val stopped = FakeScanRun<BlurryCheckpoint>(stopAfter = 1)
        runCatching { scan(items, run = stopped) }
        val checkpoint = stopped.checkpoints.single()

        calls.clear()
        scan(items.map { if (it.id == 7L) it.copy(generationModified = 9) else it }, run = FakeScanRun(resumeFrom = checkpoint))
        assertEquals(150, calls.size)

        calls.clear()
        scan(items, BlurSensitivity.High, FakeScanRun(resumeFrom = checkpoint))
        assertEquals(150, calls.size)

        calls.clear()
        scan(items, run = FakeScanRun(resumeFrom = checkpoint))
        assertEquals(50, calls.size)
    }

    // The ViewModel

    private var now = 0L
    private val scans = FakeScanRepository(scope) { ++now }
    private val access = FakeAccessRepository()
    private val mutations = FakeMediaMutations()
    private val ledger = FakeCleanupLedger()
    private val preferences: Preferences by lazy { testPreferences(tmp.root, prefsScope) }

    /** 1 blurry, 2 dark, 3 bright, 4 blurry and dark, 5 sharp, 6 a screenshot, 7 unreadable. */
    private val library = listOf(
        photo(1, 10f),
        photo(2, luma = 0.05f),
        photo(3, luma = 0.95f),
        photo(4, 10f, 0.05f),
        photo(5),
        photo(6, 10f, path = "Pictures/Screenshots/"),
        mediaItem(7),
    )
    private val media = FakeMediaRepository(library)
    private val flow = CleanupDeleteFlow(media, access, mutations, ledger)

    private fun viewModel(handle: SavedStateHandle = SavedStateHandle(), with: BlurryScanner = scanner) =
        BlurryViewModel(handle, scans, media, access, flow, scope, preferences, with)

    private fun scanned(handle: SavedStateHandle = SavedStateHandle()) = viewModel(handle).apply { scan() }

    private fun key(id: Long) = mediaItem(id).key

    private fun BlurryViewModel.shown() = visible.value!!.map { it.id }

    private fun until(check: () -> Boolean) {
        val end = System.currentTimeMillis() + 5_000
        while (!check()) {
            check(System.currentTimeMillis() < end) { "Timed out" }
            Thread.sleep(5)
        }
    }

    @Test
    fun tabsCountsAndAFreshUnmarkedResult() {
        val vm = scanned()
        assertEquals(mapOf(BlurryTab.Blurry to 2, BlurryTab.TooDark to 2, BlurryTab.Overexposed to 1), vm.counts.value)
        // Newest first by default.
        assertEquals(listOf(4L, 1L), vm.shown())
        assertTrue(vm.selection.value.keys.isEmpty())
        assertEquals(1, vm.screenshots.value)
        assertEquals(1, vm.unreadable.value)
        assertEquals(4, scans.counts.value[CleanupTool.Blurry])
        vm.setTab(BlurryTab.TooDark)
        assertEquals(listOf(4L, 2L), vm.shown())
        vm.setSort(ItemSort.Oldest)
        assertEquals(listOf(2L, 4L), vm.shown())
        vm.setTab(BlurryTab.Overexposed)
        assertEquals(listOf(3L), vm.shown())
        assertEquals(0.95f, vm.score(mediaItem(3)), 1e-6f)
    }

    /** One set of marks for all tabs; the ledger credits Blurry; a deleted photo leaves every tab; Restore returns it. */
    @Test
    fun marksAreSharedAndDeleteCreditsTheLedger() {
        val vm = scanned()
        vm.toggle(mediaItem(4))
        vm.toggle(mediaItem(1))
        vm.setTab(BlurryTab.TooDark)
        assertTrue(key(4) in vm.selection.value)
        vm.confirmDelete(listOf(mediaItem(4)))
        assertEquals(listOf(FakeMediaMutations.Call.Trash(setOf(key(4)))), mutations.calls.toList())
        assertEquals(listOf(Triple(CleanupKind.Blurry, 1, 1_000_000L)), ledger.events.value.map { Triple(it.kind, it.itemCount, it.freedBytes) })
        assertEquals(listOf(2L), vm.shown())
        assertEquals(setOf(key(1)), vm.selection.value.keys)
        assertEquals(mapOf(BlurryTab.Blurry to 1, BlurryTab.TooDark to 1, BlurryTab.Overexposed to 1), vm.counts.value)
        assertEquals(3, scans.counts.value[CleanupTool.Blurry])
        vm.delete.restore(vm.delete.outcome!!.notice!!)
        assertEquals(listOf(4L, 2L), vm.shown())
        assertEquals(4, scans.counts.value[CleanupTool.Blurry])
    }

    /** A different setting offers a rescan; the rescan uses it and starts unmarked. */
    @Test
    fun aSensitivityChangeOffersARescan() {
        val vm = scanned()
        vm.toggle(mediaItem(1))
        assertEquals(BlurSensitivity.Medium, vm.scannedWith.value)
        vm.setSensitivity(BlurSensitivity.Low)
        until { runBlocking { preferences.settings.first().blurSensitivity } == BlurSensitivity.Low && vm.sensitivity.value == BlurSensitivity.Low }
        // The result still shows Medium, so the screen offers Scan Again.
        assertEquals(BlurSensitivity.Medium, vm.scannedWith.value)
        vm.scan()
        assertEquals(BlurSensitivity.Low, vm.scannedWith.value)
        // 10 is still below 40; the dark and bright photos stay.
        assertEquals(mapOf(BlurryTab.Blurry to 2, BlurryTab.TooDark to 2, BlurryTab.Overexposed to 1), vm.counts.value)
        assertTrue(vm.selection.value.keys.isEmpty())
        // A setting written elsewhere (Settings) reaches the screen.
        runBlocking { preferences.set(PrefKeys.blurSensitivity, BlurSensitivity.High.name) }
        until { vm.sensitivity.value == BlurSensitivity.High }
    }

    @Test
    fun cancelStopsTheScanAndSavesNothing() {
        val hold = CompletableDeferred<ImageQuality?>()
        val vm = viewModel(with = BlurryScanner { _, _ -> hold.await() })
        vm.scan()
        assertTrue(CleanupTool.Blurry in scans.progress.value)
        vm.cancel()
        assertTrue(scans.progress.value.isEmpty())
        assertNull(vm.visible.value)
        assertTrue(scans.errors.value.isEmpty())
    }

    /** A library change expires the scan count; under full access a photo deleted elsewhere leaves the list (SAFE-17). */
    @Test
    fun aLibraryChangeExpiresTheCountAndPrunesUnderFullAccessOnly() = runBlocking {
        val vm = scanned()
        scans.libraryChanged()
        assertNull(scans.counts.value[CleanupTool.Blurry])
        access.current.value = AccessState(MediaAccess.Partial, canManageMedia = false, canNotify = false)
        media.emitChange(removedKeys = setOf(key(1)))
        assertEquals(listOf(4L, 1L), vm.shown())
        access.current.value = AccessState(MediaAccess.Full, canManageMedia = false, canNotify = false)
        assertEquals(listOf(4L), vm.shown())
    }

    /** A library change reads back only the result's photos it names, not the whole result. */
    @Test
    fun aChangeReadsOnlyThePhotosItNames() = runBlocking {
        val vm = scanned()
        media.itemReads.clear()
        media.emitChange(removedKeys = setOf(key(1), key(5)))
        assertEquals(listOf(setOf(key(1))), media.itemReads)
        assertEquals(listOf(4L), vm.shown())
    }

    /** A read the provider could not answer (a null cursor) does not empty the list or the count. */
    @Test
    fun anUnansweredReadKeepsTheList() = runBlocking {
        val vm = scanned()
        media.reconciliationUnavailable = true
        media.emitChange(removedKeys = library.map { it.key }.toSet())
        assertEquals(listOf(4L, 1L), vm.shown())
        assertEquals(4, scans.counts.value[CleanupTool.Blurry])
    }

    /** SAFE-13: a ViewModel rebuilt from the same SavedStateHandle (process death) keeps the marks, tab and sort. */
    @Test
    fun safe13_marksTabAndSortSurviveRecreation() {
        val handle = SavedStateHandle()
        val first = scanned(handle)
        first.toggle(mediaItem(2))
        first.setTab(BlurryTab.TooDark)
        first.setSort(ItemSort.Largest)
        val second = viewModel(afterProcessDeath(handle))
        assertEquals(setOf(key(2)), second.selection.value.keys)
        assertEquals(BlurryTab.TooDark, second.tab.value)
        assertEquals(ItemSort.Largest, second.sort.value)
    }

    /** Review in Swipe: the open tab's photos under the `blurry` deck key (PRD §2.1). */
    @Test
    fun reviewInSwipeHandsOffTheOpenTab() {
        val vm = scanned()
        vm.setTab(BlurryTab.TooDark)
        val handoff = IdHandoff()
        val route = blurryDeck(handoff, vm.visible.value!!.map { it.key })
        assertEquals("blurry", route.deckKey)
        assertEquals(listOf(key(4), key(2)), handoff.take((route.filter as SwipeFilter.Custom).handoffKey))
    }
}
