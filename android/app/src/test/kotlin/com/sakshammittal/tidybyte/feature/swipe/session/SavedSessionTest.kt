package com.sakshammittal.tidybyte.feature.swipe.session

import android.os.Parcel
import androidx.lifecycle.SavedStateHandle
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sakshammittal.tidybyte.core.data.db.AssetFingerprint
import com.sakshammittal.tidybyte.core.data.db.SwipeRecord
import com.sakshammittal.tidybyte.core.media.api.DeckDecision
import com.sakshammittal.tidybyte.core.media.api.MediaAccess
import com.sakshammittal.tidybyte.core.media.api.MediaItem
import com.sakshammittal.tidybyte.core.media.api.SwipeDecision
import com.sakshammittal.tidybyte.core.media.api.SwipeFilter
import com.sakshammittal.tidybyte.core.platform.SavedKeys
import com.sakshammittal.tidybyte.fakes.mediaItem
import com.sakshammittal.tidybyte.feature.swipe.deck.DeckAction
import com.sakshammittal.tidybyte.feature.swipe.deck.DeckCard
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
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

/** Saved decks: resume, restored marks, bursts and Start Over (PRD §2.8, AND-19). */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class SavedSessionTest {
    @get:Rule val temp = TemporaryFolder()

    private val library = (1L..4L).map { mediaItem(it, dateTakenMs = (10 - it) * 1000) }
    private val keys = library.map { it.key }
    private lateinit var h: SessionHarness

    @Before fun setUp() = Dispatchers.setMain(StandardTestDispatcher())

    @After fun tearDown() {
        if (::h.isInitialized) h.close()
        Dispatchers.resetMain()
    }

    private fun TestScope.harness(items: List<MediaItem> = library) = SessionHarness(backgroundScope, items, temp.newFolder()).also { h = it }

    private val SwipeSessionViewModel.cardKeys get() = upcoming!!.map { it.item.key }

    @Test
    fun aSavedDeckResumesWithItsUndecidedCardsAndItsMarks() = runTest {
        val first = harness().started()
        first.swipe(DeckAction.Keep)
        first.swipe(DeckAction.Delete)
        val next = h.started()
        assertEquals(keys.drop(2), next.cardKeys)
        assertEquals(listOf(keys[1]), next.pending)
        assertEquals(0, next.passed)
        assertTrue(next.history.isEmpty())
    }

    @Test
    fun manyRestoredMarksStayOutOfSavedStateAndComeBackFirstAfterProcessDeath() = runTest {
        val old = (100L..5_100L).map { mediaItem(it, dateTakenMs = 1) }
        harness(library + old)
        old.forEachIndexed { i, item -> h.deck.record("allMedia", AssetFingerprint.of(item), DeckDecision.Marked, null, item.relativePath, "old", i.toLong()) }
        val handle = SavedStateHandle()
        val second = h.started(handle = handle)
        assertEquals(old.map { it.key }, second.pending)
        h.now = 1_000_000
        second.swipe(DeckAction.Delete)
        assertEquals(listOf(keys[0]), SavedKeys.unpack(handle.get<Any>("marks")))
        val third = h.started(handle = handle.restored())
        assertEquals(old.map { it.key } + keys[0], third.pending)
        assertEquals(keys.drop(1), third.cardKeys)
        assertEquals(second.history, third.history)
    }

    @Test
    fun aFewRestoredMarksStayInSavedState() = runTest {
        harness().started().swipe(DeckAction.Delete)
        val handle = SavedStateHandle()
        h.started(handle = handle).swipe(DeckAction.Delete)
        assertEquals(keys.take(2), SavedKeys.unpack(handle.get<Any>("marks")))
    }

    /** Binder limit: marks go into saved state packed, so 5,000 of them take a few dozen KB, and they come back whole. */
    @Test
    fun marksAtTheSavedStateCapSaveCompactlyAndComeBack() = runTest {
        val old = (100_000L until 105_000L).map { mediaItem(it, dateTakenMs = 1) }
        harness(library + old)
        old.forEachIndexed { i, item -> h.deck.record("allMedia", AssetFingerprint.of(item), DeckDecision.Marked, null, item.relativePath, "old", i.toLong()) }
        val handle = SavedStateHandle()
        h.started(handle = handle)
        val parcel = Parcel.obtain()
        try {
            parcel.writeValue(handle.get<Any>("marks"))
            assertTrue("saved ${parcel.dataSize()} bytes", parcel.dataSize() < 64 * 1024)
        } finally {
            parcel.recycle()
        }
        assertEquals(old.map { it.key }, h.started(handle = handle.restored()).pending)
    }

    @Test
    fun restoredMarksDropMissingFilesUnderFullAccess() = runTest {
        harness().deck.record("allMedia", AssetFingerprint("external_primary:99", 1, null, "IMG_99.jpg", "image/jpeg"), DeckDecision.Marked, null, "DCIM/Camera/", "old", 1)
        val vm = h.started()
        assertTrue(vm.pending.isEmpty())
        assertTrue(h.deck.markedKeys("allMedia").isEmpty())
    }

    @Test
    fun restoredMarksKeepHiddenFilesUnderPartialAccess() = runTest {
        harness().deck.record("allMedia", AssetFingerprint("external_primary:99", 1, null, "IMG_99.jpg", "image/jpeg"), DeckDecision.Marked, null, "DCIM/Camera/", "old", 1)
        h.access.current.value = h.access.current.value.copy(media = MediaAccess.Partial)
        val vm = h.started()
        assertTrue(vm.pending.isEmpty())
        assertEquals(listOf("external_primary:99"), h.deck.markedKeys("allMedia"))
    }

    @Test
    fun aBurstIsOneCardAndNotSwipedYetHidesTheWholeBurstOnceAFrameIsSwiped() = runTest {
        val cover = mediaItem(10, displayName = "00000IMG_00000_BURST20240101123456789_COVER.jpg", dateTakenMs = 5_000)
        val frame = mediaItem(11, displayName = "00001IMG_00001_BURST20240101123456789.jpg", dateTakenMs = 5_001)
        val other = mediaItem(12, dateTakenMs = 1_000)
        val vm = harness(listOf(cover, frame, other)).started(SwipeFilter.NotSwipedYet)
        assertEquals(listOf(DeckCard(cover, isBurst = true), DeckCard(other)), vm.upcoming)
        h.deck.upsertRecord(SwipeRecord(frame.key, SwipeDecision.Kept, null, 1))
        assertEquals(listOf(other.key), h.started(SwipeFilter.NotSwipedYet).cardKeys)
    }

    @Test
    fun deckCardsKeepTheQueryOrderAndFlagMotionPhotos() {
        val big = mediaItem(1, sizeBytes = 9)
        val motion = mediaItem(2, displayName = "PXL_1.MP.jpg", sizeBytes = 5)
        val small = mediaItem(3, sizeBytes = 1)
        val cards = deckCards(listOf(big, motion, small), swiped = setOf(small.key))
        assertEquals(listOf(DeckCard(big), DeckCard(motion, isMotionPhoto = true)), cards)
    }

    @Test
    fun startOverBringsBackKeepsSkipsAndAlbumsAndKeepsTheMarks() = runTest {
        val vm = harness(library.take(3)).started()
        vm.swipe(DeckAction.Keep)
        vm.swipe(DeckAction.Delete)
        vm.swipe(DeckAction.Skip)
        assertTrue(vm.canStartOver)
        assertTrue(vm.showCompletion)
        vm.startOver()!!.join()
        assertEquals(listOf(keys[0], keys[2]), vm.cardKeys)
        assertEquals(listOf(keys[1]), vm.pending)
        assertEquals(mapOf(keys[1] to DeckDecision.Marked), h.deck.decisions("allMedia").associate { it.assetKey to it.decision })
        assertEquals(0, vm.passed)
        assertTrue(vm.history.isEmpty())
    }

    @Test
    fun aFinishedSavedDeckOffersStartOver() = runTest {
        val vm = harness(library.take(1)).started()
        vm.swipe(DeckAction.Keep)
        assertEquals(SessionEnd.CaughtUp, vm.end)
        assertEquals(SessionEnd.CaughtUp, h.started().end)
    }

    @Test
    fun startOverWaitsWhileTheDeckHasQueuedMoves() = runTest {
        val vm = harness(library.take(2)).started()
        vm.decide(vm.top, DeckAction.Album)
        vm.pickAlbum("Pictures/Trips/")!!.join()
        vm.swipe(DeckAction.Keep)
        vm.startOverBlocked.first { it }
        assertNull(vm.startOver())
        assertTrue(vm.upcoming!!.isEmpty())
        h.moves.markApplied(keys[0], 2)
        vm.startOverBlocked.first { !it }
        vm.startOver()!!.join()
        assertEquals(keys.take(2), vm.cardKeys)
    }

    @Test
    fun notSwipedYetAndLargestFirstNeverStartOver() = runTest {
        val notSwiped = harness(library.take(1)).started(SwipeFilter.NotSwipedYet)
        notSwiped.swipe(DeckAction.Keep)
        assertFalse(notSwiped.canStartOver)
        assertEquals(SessionEnd.AllReviewed, notSwiped.end)
        val largest = h.started(SwipeFilter.LargestFirst)
        assertTrue(largest.upcoming!!.isEmpty())
        assertFalse(largest.canStartOver)
        assertEquals(SessionEnd.Empty, largest.end)
    }

    @Test
    fun notSwipedYetUndoAfterProcessDeathBringsTheKeptCardBack() = runTest {
        val handle = SavedStateHandle()
        harness().started(SwipeFilter.NotSwipedYet, handle = handle).swipe(DeckAction.Keep)
        val second = h.started(SwipeFilter.NotSwipedYet, handle = handle.restored())
        assertEquals(keys.drop(1), second.cardKeys)
        second.undo()!!.join()
        second.idle()
        assertEquals(keys, second.cardKeys)
        assertEquals(0, second.passed)
        assertNull(h.record(keys[0]))
    }

    @Test
    fun largestFirstUndoOfAnAlbumAfterProcessDeathBringsTheCardBack() = runTest {
        val handle = SavedStateHandle()
        val first = harness().started(SwipeFilter.LargestFirst, handle = handle)
        val filed = first.top.key
        first.decide(first.top, DeckAction.Album)
        first.pickAlbum("Pictures/Trips/")!!.join()
        val second = h.started(SwipeFilter.LargestFirst, handle = handle.restored())
        assertFalse(filed in second.cardKeys)
        second.undo()!!.join()
        second.idle()
        assertEquals(filed, second.top.key)
        assertEquals(0, second.passed)
        assertNull(h.moves.get(filed))
    }

    @Test
    fun aCustomDeckReadsItsHandoffOnceAndTryAgainReusesIt() = runTest {
        var reads = 0
        val vm = harness().session(SwipeFilter.Custom("handoff"), deckKey = null, customKeys = { reads++; listOf(keys[2], keys[0]) })
        vm.idle()
        assertEquals(listOf(keys[2], keys[0]), vm.cardKeys)
        vm.load().join()
        assertEquals(listOf(keys[2], keys[0]), vm.cardKeys)
        assertEquals(1, reads)
        assertFalse(vm.canStartOver)
    }

    /** W3-A question 3: the handoff list lives in memory, so after process death the Custom deck has no cards. */
    @Test
    fun aCustomDeckAfterProcessDeathShowsTheLostPanel() = runTest {
        val handle = SavedStateHandle()
        val first = harness().session(SwipeFilter.Custom("handoff"), deckKey = null, handle = handle, customKeys = { listOf(keys[2], keys[0]) })
        first.idle()
        first.swipe(DeckAction.Keep)
        val second = h.session(SwipeFilter.Custom("handoff"), deckKey = null, handle = handle.restored(), customKeys = { null })
        second.idle()
        assertTrue(second.handoffLost)
        assertEquals(emptyList<String>(), second.cardKeys)
        assertFalse(second.showCompletion)
        assertEquals(SessionEnd.Lost, second.end)
    }

    @Test
    fun aLostCustomDeckWithMarksShowsTheReviewFirst() = runTest {
        val handle = SavedStateHandle()
        val first = harness().session(SwipeFilter.Custom("handoff"), deckKey = null, handle = handle, customKeys = { listOf(keys[2], keys[0]) })
        first.idle()
        first.swipe(DeckAction.Delete)
        val second = h.session(SwipeFilter.Custom("handoff"), deckKey = null, handle = handle.restored(), customKeys = { null })
        second.idle()
        assertEquals(listOf(keys[2]), second.pending)
        assertTrue(second.showCompletion)
    }
}
