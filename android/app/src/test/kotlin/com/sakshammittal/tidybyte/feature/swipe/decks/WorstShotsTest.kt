package com.sakshammittal.tidybyte.feature.swipe.decks

import androidx.lifecycle.SavedStateHandle
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sakshammittal.tidybyte.core.analysis.image.Exposure
import com.sakshammittal.tidybyte.core.analysis.quality.qualityScore
import com.sakshammittal.tidybyte.core.data.scan.SavedScanStore
import com.sakshammittal.tidybyte.core.media.api.MediaAccess
import com.sakshammittal.tidybyte.core.media.api.MediaItem
import com.sakshammittal.tidybyte.core.media.api.SwipeFilter
import com.sakshammittal.tidybyte.core.media.api.deckKey
import com.sakshammittal.tidybyte.fakes.mediaItem
import com.sakshammittal.tidybyte.feature.swipe.session.SessionHarness
import com.sakshammittal.tidybyte.feature.swipe.session.SwipeSessionViewModel
import com.sakshammittal.tidybyte.feature.swipe.session.deckCards
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith

/** Worst Shots (PRD §2.11, AND-20): the score, the edge, the candidates, the order, the cache and the library change. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class WorstShotsTest {
    @get:Rule val temp = TemporaryFolder()
    private var harness: SessionHarness? = null

    @Before fun setUp() = Dispatchers.setMain(StandardTestDispatcher())

    @After fun tearDown() {
        harness?.close()
        Dispatchers.resetMain()
    }

    @Test fun qualityWeightsSharpnessExposureAndEyesAsPrdSection211() {
        // S = 150 / 300 = 0.5, E = 1, F = 1 (no face): 0.5 x 0.5 + 0.3 x 1 + 0.2 x 1.
        assertEquals(0.75f, qualityScore(150f, Exposure(0.5f, 0f, 0f), null), 1e-6f)
        // A dark photo: E = (1 - 2 x 0.4) x 0.4 = 0.08, and a closed eye at 0.5: 0.25 + 0.024 + 0.1.
        assertEquals(0.374f, qualityScore(150f, Exposure(0.1f, 0f, 0f), 0.5f), 1e-6f)
    }

    @Test fun aPhotoIsWorstOnlyBelowTheEdge() = runTest {
        val scanner = WorstShotsScanner(null) { PhotoScore(if (it.id == 1L) 0.349f else 0.35f, utility = false) }
        val worst = scanner.scan(listOf(mediaItem(1), mediaItem(2)), full = true) {}
        assertEquals(listOf(1L), worst.map { it.item.id })
    }

    @Test fun aPhotoThatCannotBeScoredIsSkippedAndTheScanGoesOn() = runTest {
        val scanner = WorstShotsScanner(null) { if (it.id == 1L) error("bad file") else PhotoScore(0.1f, utility = false) }
        val worst = scanner.scan(listOf(mediaItem(1), mediaItem(2)), full = true) {}
        assertEquals(listOf(2L), worst.map { it.item.id })
    }

    @Test fun aUtilityPhotoIsNeverWorst() = runTest {
        val scanner = WorstShotsScanner(null) { PhotoScore(0.1f, utility = true) }
        assertTrue(scanner.scan(listOf(mediaItem(1)), full = true) {}.isEmpty())
    }

    @Test fun candidatesExcludeFavoritesAndScreenshotsAndBurstFrames() {
        val cover = mediaItem(10, displayName = "00000IMG_00000_BURST20240101123456789_COVER.jpg", dateTakenMs = 5_000)
        val frame = mediaItem(11, displayName = "00001IMG_00001_BURST20240101123456789.jpg", dateTakenMs = 5_001)
        val favorite = mediaItem(20, isFavorite = true)
        val screenshot = mediaItem(21, displayName = "Screenshot_21.png", relativePath = "Pictures/Screenshots/")
        val plain = mediaItem(22)
        val cards = deckCards(listOf(cover, frame, favorite, screenshot, plain), emptySet())
        assertEquals(listOf(10L, 22L), worstShotCandidates(cards).map { it.id })
    }

    @Test fun worstShotsSortByScoreThenOldestThenKey() = runTest {
        val scores = mapOf(1L to 0.2f, 2L to 0.2f, 3L to 0.1f)
        val scanner = WorstShotsScanner(null) { PhotoScore(scores.getValue(it.id), utility = false) }
        val photos = listOf(mediaItem(1, dateTakenMs = 3_000), mediaItem(2, dateTakenMs = 1_000), mediaItem(3, dateTakenMs = 2_000))
        assertEquals(listOf(3L, 2L, 1L), scanner.scan(photos, full = true) {}.map { it.item.id })
    }

    @Test fun aSecondScanScoresOnlyNewOrChangedPhotos() = runTest {
        val store = SavedScanStore(temp.newFolder("scans"))
        val scored = mutableListOf<Long>()
        val scanner = WorstShotsScanner(store) {
            scored += it.id
            PhotoScore(0.1f, utility = false)
        }
        scanner.scan(listOf(mediaItem(1), mediaItem(2)), full = true) {}
        scored.clear()
        val worst = scanner.scan(listOf(mediaItem(1), mediaItem(2, sizeBytes = 2_000_000), mediaItem(3)), full = true) {}
        assertEquals(listOf(2L, 3L), scored)
        assertEquals(listOf(1L, 2L, 3L), worst.map { it.item.id }.sorted())
    }

    @Test fun anEditedGenerationInvalidatesAnOtherwiseIdenticalCacheEntry() = runTest {
        var calls = 0
        val scanner = WorstShotsScanner(SavedScanStore(temp.newFolder())) {
            calls++
            PhotoScore(0.1f, utility = false)
        }
        val item = mediaItem(1)
        scanner.scan(listOf(item), full = true) {}
        scanner.scan(listOf(item.copy(generationModified = item.generationModified + 1)), full = true) {}
        assertEquals(2, calls)
    }

    @Test fun aCacheWriteFailureDoesNotBlockTheDeck() = runTest {
        // A file at the expected directory path cannot hold a checkpoint.
        val blocked = temp.newFile()
        val scanner = WorstShotsScanner(SavedScanStore(blocked)) { PhotoScore(0.1f, utility = false) }
        assertEquals(listOf(1L), scanner.scan(listOf(mediaItem(1)), full = true) {}.map { it.item.id })
    }

    @Test fun aFullScanCannotPublishOrCheckpointAfterAccessNarrows() = runTest {
        val h = harness(listOf(mediaItem(1), mediaItem(2)))
        val dir = temp.newFolder()
        var narrowed = false
        val scanner = WorstShotsScanner(SavedScanStore(dir)) {
            if (!narrowed) {
                narrowed = true
                h.access.current.value = h.access.current.value.copy(media = MediaAccess.Partial)
            }
            PhotoScore(0.1f, utility = false)
        }
        val vm = worstShotsSession(h, scanner)
        awaitLoaded(vm)
        assertTrue(vm.libraryChanged)
        assertTrue(vm.upcoming!!.isEmpty())
        assertTrue(dir.listFiles()!!.isEmpty())
        vm.load()
        awaitLoaded(vm)
        assertFalse(vm.libraryChanged)
        assertEquals(2, vm.upcoming!!.size)
        assertTrue(dir.listFiles()!!.isEmpty())
    }

    @Test fun retryCoalescesWhileRunningAndRecoversWhenNoCandidateCouldBeAnalyzed() = runTest {
        val h = harness(listOf(mediaItem(1)))
        val gate = CompletableDeferred<Unit>()
        var calls = 0
        val vm = worstShotsSession(h, WorstShotsScanner(null) {
            if (++calls == 1) {
                gate.await()
                null
            } else {
                PhotoScore(0.1f, utility = false)
            }
        })
        assertSame(vm.load(), vm.load())
        gate.complete(Unit)
        awaitLoaded(vm)
        assertTrue(vm.analysisFailed)
        assertNull(vm.analysisProgress)
        assertTrue(vm.upcoming!!.isEmpty())
        vm.load()
        awaitLoaded(vm)
        assertFalse(vm.analysisFailed)
        assertEquals(listOf(1L), vm.upcoming!!.map { it.item.id })
        assertEquals(2, calls)
    }

    @Test fun aLibraryChangeDuringTheScanShowsTheErrorAndNoCards() = runTest {
        val h = harness(listOf(mediaItem(1), mediaItem(2)))
        // The first photo changes the library, as a MediaStore observer would during a scan.
        val scanner = WorstShotsScanner(null) {
            h.media.emitChange()
            PhotoScore(0.1f, utility = false)
        }
        val vm = worstShotsSession(h, scanner)
        awaitLoaded(vm)
        assertTrue(vm.libraryChanged)
        assertTrue(vm.upcoming!!.isEmpty())
    }

    @Test fun theDeckHoldsTheWorstCandidatesWorstFirst() = runTest {
        val h = harness(listOf(mediaItem(1), mediaItem(2, isFavorite = true), mediaItem(3), mediaItem(4)))
        // Photo 2 is a favorite: it is never scored, so [getValue] would throw for it.
        val scores = mapOf(1L to 0.30f, 3L to 0.10f, 4L to 0.50f)
        val vm = worstShotsSession(h, WorstShotsScanner(null) { PhotoScore(scores.getValue(it.id), utility = false) })
        awaitLoaded(vm)
        assertEquals(listOf(3L, 1L), vm.upcoming!!.map { it.item.id })
    }

    private fun TestScope.harness(library: List<MediaItem>): SessionHarness =
        SessionHarness(backgroundScope, library, temp.newFolder()).also { harness = it }

    private fun TestScope.worstShotsSession(h: SessionHarness, scanner: WorstShotsScanner) = SwipeSessionViewModel(
        SavedStateHandle(), SwipeFilter.WorstShots, SwipeFilter.WorstShots.deckKey, h.media, h.deck, h.moves, h.mutations, h.flow,
        h.access, h.preferences, backgroundScope, clock = { h.now }, worstShots = scanner,
    )

    /** Scoring hops to Default, so the test advances its queue and yields until the deck is set. */
    private fun TestScope.awaitLoaded(vm: SwipeSessionViewModel) {
        val end = System.currentTimeMillis() + 5_000
        while (vm.upcoming == null) {
            check(System.currentTimeMillis() < end) { "Worst Shots did not load in 5 s" }
            advanceUntilIdle()
            Thread.sleep(5)
        }
    }
}
