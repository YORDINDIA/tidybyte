package com.sakshammittal.tidybyte.feature.swipe.motion

import android.content.Context
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.lifecycle.SavedStateHandle
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sakshammittal.tidybyte.core.analysis.api.AnalysisEngine
import com.sakshammittal.tidybyte.core.analysis.api.MotionPhotoInfo
import com.sakshammittal.tidybyte.core.data.db.TidyDatabase
import com.sakshammittal.tidybyte.core.media.api.DeckDecision
import com.sakshammittal.tidybyte.core.media.api.MediaItem
import com.sakshammittal.tidybyte.core.work.compression.CompressionRunner
import com.sakshammittal.tidybyte.fakes.FakeAnalysisEngine
import com.sakshammittal.tidybyte.fakes.FakeMediaRepository
import com.sakshammittal.tidybyte.fakes.mediaItem
import com.sakshammittal.tidybyte.feature.swipe.deck.DeckAction
import com.sakshammittal.tidybyte.feature.swipe.deck.resolveRelease
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** The Motion Photo swipe review (AND-34 part 2): directions, Convert gate, Convert Now, the end grid and resume. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class MotionReviewTest {
    // Newest first in the library; the deck shows them in handoff order: 1, 2, 3.
    private val library = (1L..3L).map { mediaItem(it, dateTakenMs = (10 - it) * 1000) }
    private val keys = library.map { it.key }
    private val info = MotionPhotoInfo(videoOffsetFromEnd = 3_200_000, videoLength = 3_200_000, presentationTimestampUs = 0)
    private val media = FakeMediaRepository(library)
    private val analysis = FakeAnalysisEngine().apply { keys.forEach { motionPhotos[it] = info } }
    private val starts = mutableListOf<Pair<List<MediaItem>, Boolean>>()
    private var result = CompressionRunner.Start.Started
    private lateinit var db: TidyDatabase

    @Before fun setUp() {
        Dispatchers.setMain(StandardTestDispatcher())
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), TidyDatabase::class.java)
            .allowMainThreadQueries().build()
    }

    @After fun tearDown() {
        db.close()
        Dispatchers.resetMain()
    }

    private fun TestScope.vm(
        handoff: List<String>? = keys,
        handle: SavedStateHandle = SavedStateHandle(),
        recover: (suspend () -> List<MediaItem>?)? = null,
        excluded: suspend () -> Set<String> = { emptySet() },
    ) = MotionReviewViewModel(
        handle, handoff, media, db.deck(), analysis, excluded = excluded,
        start = { items, replace -> starts += items to replace; result },
        appScope = backgroundScope, clock = { 1_000L }, recover = recover,
    )

    /** The VM after its load and its queued writes. */
    private suspend fun MotionReviewViewModel.ready() = also { idle() }

    private suspend fun decisions() = db.deck().decisions(MotionReviewViewModel.DECK).associate { it.assetKey to it.decision }

    // Directions (SAFE-01)

    /** The release the screen resolves: a drag of [dx], [dy] px on a 300 x 500 px card, no velocity, 1 px per dp. */
    private fun release(dx: Float, dy: Float, isRtl: Boolean) =
        motionDecision(resolveRelease(Offset(dx, dy), Offset.Zero, Size(300f, 500f), density = 1f, isRtl = isRtl))

    @Test fun safe01ForwardConvertsAndBackwardKeepsTheMotionInLtr() {
        assertEquals(true, release(200f, 0f, isRtl = false))
        assertEquals(false, release(-200f, 0f, isRtl = false))
    }

    @Test fun safe01IsMirroredInRtl() {
        assertEquals(true, release(-200f, 0f, isRtl = true))
        assertEquals(false, release(200f, 0f, isRtl = true))
    }

    @Test fun anUpwardDragSnapsBack() {
        assertNull(release(0f, -400f, isRtl = false))
        assertNull(motionDecision(DeckAction.Skip))
        assertNull(motionDecision(null))
    }

    @Test fun aFastFlickDecidesLikeTheSwipeDeck() {
        // A short drag with a fast release commits through the shared flick prediction.
        assertEquals(true, motionDecision(resolveRelease(Offset(30f, 0f), Offset(2_000f, 0f), Size(300f, 500f), 1f, isRtl = false)))
    }

    // Convert Now (SAFE-03) and the Convert gate (SAFE-02)

    @Test fun safe03NothingConvertsBeforeConvertNow() = runTest {
        val vm = vm().ready()
        keys.forEach { vm.setShown(it, true) }
        vm.decide(convert = true)?.join()
        vm.decide(convert = false)?.join()
        vm.decide(convert = true)?.join()
        assertTrue(starts.isEmpty())
        assertTrue(vm.review.value)

        var started = false
        vm.convertNow { started = true }
        advanceUntilIdle()
        assertTrue(started)
        assertEquals(listOf(keys[0], keys[2]), starts.single().first.map { it.key })
        assertFalse(starts.single().second)
    }

    @Test fun safe02ConvertIsRefusedUntilTheImageHasShown() = runTest {
        val vm = vm().ready()
        assertNull(vm.decide(convert = true))
        assertEquals(MotionNotice.ConvertOff, vm.notice.value)
        assertEquals(0, vm.state.value!!.index)

        // Keep the motion does not need the image.
        vm.decide(convert = false)?.join()
        assertEquals(1, vm.state.value!!.index)
        vm.setShown(keys[1], true)
        vm.decide(convert = true)?.join()
        assertEquals(2, vm.state.value!!.index)
    }

    @Test fun aNotStartedBatchKeepsTheDecisions() = runTest {
        result = CompressionRunner.Start.NotEnoughSpace
        val vm = vm().ready()
        keys.forEach { vm.setShown(it, true) }
        vm.decide(convert = true)?.join()
        vm.decide(convert = true)?.join()
        vm.decide(convert = false)?.join()

        var started = false
        vm.convertNow { started = true }
        advanceUntilIdle()
        assertFalse(started)
        assertEquals(MotionNotice.NotStarted(CompressionRunner.Start.NotEnoughSpace), vm.notice.value)
        assertEquals(2, decisions().count { it.value == DeckDecision.Convert })
    }

    @Test fun convertNowRequiresReviewAgainWhenOneMarkedItemIsNotAMotionPhoto() = runTest {
        analysis.motionPhotos.remove(keys[1])
        val vm = vm().ready()
        keys.forEach { vm.setShown(it, true) }
        vm.decide(convert = true)?.join()
        vm.decide(convert = true)?.join()
        vm.decide(convert = false)?.join()

        vm.convertNow {}
        advanceUntilIdle()
        assertTrue(starts.isEmpty())
        assertEquals(MotionNotice.LibraryChanged, vm.notice.value)
        assertEquals(listOf(keys[0]), vm.state.value!!.markedIds)

        vm.convertNow {}
        advanceUntilIdle()
        assertEquals(listOf(keys[0]), starts.single().first.map { it.key })
    }

    @Test fun theMarksCannotChangeWhileConvertNowChecksThem() = runTest {
        // Parsing a Motion Photo reads the file; hold it so the preflight is still running.
        val parsing = CompletableDeferred<Unit>()
        val slow = object : AnalysisEngine by analysis {
            override suspend fun motionPhoto(item: MediaItem): MotionPhotoInfo? {
                parsing.await()
                return analysis.motionPhoto(item)
            }
        }
        val vm = MotionReviewViewModel(
            SavedStateHandle(), keys, media, db.deck(), slow, excluded = { emptySet() },
            start = { items, replace -> starts += items to replace; result },
            appScope = backgroundScope, clock = { 1_000L },
        ).ready()
        keys.forEach { vm.setShown(it, true) }
        vm.decide(convert = false)?.join()
        vm.decide(convert = false)?.join()
        vm.decide(convert = true)?.join()
        var started = false
        vm.convertNow { started = true }
        runCurrent()
        assertTrue(vm.startingConversion.value)

        // Undo would unmark the last photo after Convert Now had read it; every other change is refused too.
        assertNull(vm.undo())
        assertNull(vm.toggle(keys[2]))
        assertNull(vm.decide(convert = false))
        assertNull(vm.startOver())
        vm.resume()
        assertTrue(vm.review.value)

        parsing.complete(Unit)
        advanceUntilIdle()
        assertTrue(started)
        assertEquals(listOf(keys[2]), starts.single().first.map { it.key })
        assertEquals(listOf(keys[2]), vm.state.value!!.markedIds)
    }

    @Test fun convertNowRefusesAChangedMediaStoreIdentity() = runTest {
        val vm = vm().ready()
        vm.setShown(keys[0], true)
        vm.decide(convert = true)?.join()
        // Same name, size and capture date: only the MediaStore edit generation changed.
        media.library = library.map { if (it.key == keys[0]) it.copy(generationModified = it.generationModified + 1) else it }

        vm.convertNow { error("changed media must not start conversion") }
        advanceUntilIdle()

        assertTrue(starts.isEmpty())
        assertEquals(MotionNotice.LibraryChanged, vm.notice.value)
        assertFalse(vm.startingConversion.value)
    }

    @Test fun aReopenedFinishedDeckShowsItsReviewAndNeverTrustsChangedSavedMarks() = runTest {
        val first = vm().ready()
        keys.forEach {
            first.setShown(it, true)
            first.decide(convert = true)?.join()
        }

        val finished = vm().ready()
        assertTrue(finished.review.value)
        assertEquals(keys, finished.state.value!!.markedIds)

        media.library = library.map { if (it.key == keys[0]) it.copy(sizeBytes = 99_000) else it }
        val changed = vm().ready()
        assertFalse(changed.review.value)
        assertEquals(keys[0], changed.state.value!!.current)
        assertEquals(keys.drop(1), changed.state.value!!.markedIds)
    }

    // Decisions, undo and resume (SAFE-13)

    @Test fun aDecisionIsWrittenToTheDeckAndNotToSwipeHistory() = runTest {
        val vm = vm().ready()
        vm.setShown(keys[0], true)
        vm.decide(convert = true)?.join()
        assertEquals(mapOf(keys[0] to DeckDecision.Convert), decisions())
        assertTrue(db.deck().swipedKeys().isEmpty())
    }

    @Test fun undoRemovesTheNewestDecision() = runTest {
        val vm = vm().ready()
        vm.setShown(keys[0], true)
        vm.decide(convert = true)?.join()
        vm.undo()?.join()
        vm.idle()
        assertEquals(emptyMap<String, DeckDecision>(), decisions())
        assertEquals(0, vm.state.value!!.index)
        assertNull(vm.undo())
    }

    @Test fun aRestoredVisitResumesAfterTheDecidedPhotos() = runTest {
        val first = vm().ready()
        keys.forEach { first.setShown(it, true) }
        first.decide(convert = true)?.join()
        first.decide(convert = false)?.join()
        first.idle()

        val second = vm().ready()
        val deck = second.state.value!!
        assertEquals(2, deck.index)
        assertEquals(2, deck.undoFloor)
        assertEquals(mapOf(keys[0] to true, keys[1] to false), deck.decisions)
        assertFalse(deck.canUndo)
    }

    @Test fun ofPutsTheDecidedPhotosFirst() {
        val deck = MotionReviewDeck.of(listOf("a", "b", "c"), mapOf("c" to true, "x" to false))
        assertEquals(listOf("c", "a", "b"), deck.ids)
        assertEquals(1, deck.index)
        assertEquals(mapOf("c" to true), deck.decisions)
    }

    @Test fun aLostHandoffLeavesAnEmptyDeck() = runTest {
        val vm = vm(handoff = null).ready()
        assertTrue(vm.state.value!!.ids.isEmpty())
        assertTrue(vm.state.value!!.isFinished)
    }

    @Test fun recoveredReviewAfterProcessRecreationUsesDurableOrderAndNoSavedStateIds() = runTest {
        val state = SavedStateHandle()
        val first = vm(handoff = null, handle = state, recover = { library.reversed() }).ready()
        first.setShown(keys.last(), true)
        first.decide(convert = true)?.join()
        first.openReview()
        first.idle()
        assertTrue(state.keys().none { state.get<Any?>(it) is Collection<*> })

        // A new VM has no in-memory handoff or review list but does have the restored route's token callback.
        val second = vm(handoff = null, handle = state, recover = { library.reversed() }).ready()
        advanceUntilIdle()
        assertEquals(keys.reversed(), second.state.value!!.ids)
        assertEquals(listOf(keys.last()), second.state.value!!.markedIds)
        assertEquals(listOf(keys.last()), second.reviewKeys.value)
    }

    @Test fun reviewExitCancelKeepsMarksAndDiscardRemovesOnlyThisDeckQueue() = runTest {
        val vm = vm(handoff = keys.take(1)).ready()
        vm.setShown(keys[0], true)
        vm.decide(convert = true)?.join()
        assertTrue(vm.needsDeletionDecision)
        vm.requestDeletionReview()
        assertTrue(vm.confirmExit.value)
        vm.cancelExit()
        assertEquals(mapOf(keys[0] to DeckDecision.Convert), decisions())
        vm.requestDeletionReview()
        assertTrue(vm.discardAndConfirm())
        assertTrue(decisions().isEmpty())
    }

    @Test fun aVerifiedExistingStillRemovesItsSavedMotionDecision() = runTest {
        val first = vm().ready()
        first.setShown(keys[0], true)
        first.decide(convert = true)?.join()

        val restored = vm(excluded = { setOf(keys[0]) }).ready()
        assertEquals(keys.drop(1), restored.state.value!!.ids)
        assertTrue(decisions().isEmpty())
    }

    // The end grid

    @Test fun theEndGridTogglesDiscardsAndStartsOver() = runTest {
        val vm = vm().ready()
        keys.forEach { vm.setShown(it, true) }
        vm.decide(convert = true)?.join()
        vm.decide(convert = false)?.join()
        vm.decide(convert = true)?.join()
        // Finishing the deck opens the grid with the marked photos listed.
        assertTrue(vm.review.value)
        val marked = listOf(keys[0], keys[2])
        // The Room write barrier does not synchronize the eagerly combined grid flow.
        assertEquals(marked, withTimeout(5_000) { vm.reviewKeys.first { it.isNotEmpty() } })

        vm.toggle(keys[0])?.join()
        assertEquals(DeckDecision.KeepMotion, decisions()[keys[0]])
        assertEquals(marked, vm.reviewKeys.value)

        assertTrue(vm.discardAndConfirm())
        vm.idle()
        assertEquals(mapOf(keys[0] to DeckDecision.KeepMotion, keys[1] to DeckDecision.KeepMotion), decisions())

        vm.startOver()?.join()
        vm.idle()
        assertEquals(emptyMap<String, DeckDecision>(), decisions())
        assertEquals(0, vm.state.value!!.index)
        assertFalse(vm.review.value)
        assertTrue(withTimeout(5_000) { vm.reviewKeys.first { it.isEmpty() } }.isEmpty())
    }

    @Test fun keepForLaterLeavesTheDecisionsInTheDeck() = runTest {
        val vm = vm().ready()
        keys.forEach { vm.setShown(it, true) }
        vm.decide(convert = true)?.join()
        vm.decide(convert = true)?.join()
        vm.decide(convert = true)?.join()
        vm.idle()
        // The screen only exits here: the decisions stay for the next visit.
        assertEquals(3, decisions().size)
        assertTrue(starts.isEmpty())
    }
}
