package com.sakshammittal.tidybyte.feature.swipe.session

import androidx.lifecycle.SavedStateHandle
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sakshammittal.tidybyte.core.data.api.CleanupKind
import com.sakshammittal.tidybyte.core.data.db.AssetFingerprint
import com.sakshammittal.tidybyte.core.data.db.MoveState
import com.sakshammittal.tidybyte.core.data.db.SwipeDeckEntry
import com.sakshammittal.tidybyte.core.data.db.SwipeRecord
import com.sakshammittal.tidybyte.core.media.api.DeckDecision
import com.sakshammittal.tidybyte.core.media.api.MediaAccess
import com.sakshammittal.tidybyte.core.media.api.MediaItem
import com.sakshammittal.tidybyte.core.media.api.MediaMutations
import com.sakshammittal.tidybyte.core.media.api.MediaQuery
import com.sakshammittal.tidybyte.core.media.api.MediaRepository
import com.sakshammittal.tidybyte.core.media.api.MutationResult
import com.sakshammittal.tidybyte.core.media.api.SwipeDecision
import com.sakshammittal.tidybyte.core.media.api.SwipeFilter
import com.sakshammittal.tidybyte.core.media.delete.CleanupDeleteFlow
import com.sakshammittal.tidybyte.core.media.delete.DeleteOutcome
import com.sakshammittal.tidybyte.fakes.FakeMediaMutations.Call
import com.sakshammittal.tidybyte.fakes.mediaItem
import com.sakshammittal.tidybyte.feature.swipe.deck.DeckAction
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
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

/** Decisions, undo (PRD §2.7) and the commit (PRD §2.5) of the swipe session, on Room and the fakes. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class SwipeSessionTest {
    @get:Rule val temp = TemporaryFolder()

    // Newest first: the deck shows 1, 2, 3, 4.
    private val library = (1L..4L).map { mediaItem(it, dateTakenMs = (10 - it) * 1000) }
    private val keys = library.map { it.key }
    private lateinit var h: SessionHarness

    @Before fun setUp() = Dispatchers.setMain(StandardTestDispatcher())

    @After fun tearDown() {
        if (::h.isInitialized) h.close()
        Dispatchers.resetMain()
    }

    private fun TestScope.harness() = SessionHarness(backgroundScope, library, temp.newFolder()).also { h = it }

    private suspend fun decisions() = h.deck.decisions("allMedia").associate { it.assetKey to it.decision }

    private suspend fun SwipeSessionViewModel.file(path: String) {
        decide(top, DeckAction.Album)
        pickAlbum(path)!!.join()
    }

    private suspend fun SwipeSessionViewModel.undoNow() {
        undo()?.join()
        idle()
    }

    @Test
    fun interruptedLibraryReadCanBeRetriedWithoutLosingTheNextCard() = runTest {
        val harness = harness()
        var fail = true
        val transient = object : MediaRepository by harness.media {
            override suspend fun queryForReconciliation(query: MediaQuery, requiredKeys: Collection<String>): List<MediaItem>? {
                if (fail) throw SecurityException("Permission changed while reading")
                return harness.media.queryForReconciliation(query, requiredKeys)
            }
        }
        val vm = harness.session(media = transient)
        vm.idle()
        assertTrue(vm.analysisFailed)
        assertFalse(vm.showCompletion)
        fail = false
        vm.load().join()
        assertFalse(vm.analysisFailed)
        assertEquals(keys, vm.upcoming!!.map { it.item.key })
    }

    @Test
    fun aMissingCursorDoesNotReportAnEmptyOrCompletedDeck() = runTest {
        val harness = harness()
        val interrupted = object : MediaRepository by harness.media {
            override suspend fun queryForReconciliation(query: MediaQuery, requiredKeys: Collection<String>): List<MediaItem>? = null
        }
        val vm = harness.session(media = interrupted)
        vm.idle()
        assertTrue(vm.analysisFailed)
        assertNull(vm.upcoming)
        assertFalse(vm.showCompletion)
        assertEquals(emptyList<String>(), h.deck.swipedKeys())
    }

    // Decisions (PRD §2.5 step 1, §2.6)

    @Test
    fun keepWritesADeckRowAndASwipeRecord() = runTest {
        val vm = harness().started()
        vm.swipe(DeckAction.Keep)
        assertEquals(listOf(SwipeDeckEntry("allMedia", keys[0], DeckDecision.Keep, 1_000)), h.deck.decisions("allMedia"))
        assertEquals(listOf(keys[0]), h.deck.swipedKeys())
        assertEquals(1, vm.passed)
        assertEquals(keys.drop(1), vm.upcoming!!.map { it.item.key })
    }

    @Test
    fun skipWritesASkipRowAndASkippedRecord() = runTest {
        val vm = harness().started()
        vm.swipe(DeckAction.Skip)
        assertEquals(mapOf(keys[0] to DeckDecision.Skip), decisions())
        assertEquals(listOf(keys[0]), h.deck.swipedKeys())
    }

    @Test
    fun aMarkWritesADeckRowAndNoSwipeRecord() = runTest {
        val vm = harness().started()
        vm.swipe(DeckAction.Delete)
        assertEquals(mapOf(keys[0] to DeckDecision.Marked), decisions())
        assertTrue(h.deck.swipedKeys().isEmpty())
        assertEquals(listOf(keys[0]), vm.pending)
        assertTrue(h.mutations.calls.isEmpty())
    }

    @Test
    fun aMarkShowsNoSnackbarAndTheActionRowUndoUnmarksIt() = runTest {
        val vm = harness().started()
        repeat(4) {
            vm.swipe(DeckAction.Delete)
            // The banner covered the next card's badges, Favorite among them.
            assertNull(vm.notice)
        }
        vm.undo()!!.join()
        assertEquals(keys.take(3), vm.pending)
        assertEquals(keys[3], vm.top.key)
        assertNull(vm.notice)
    }

    @Test
    fun anAlbumWaitsForThePickerThenQueuesAMoveAndCountsAsOrganized() = runTest {
        val vm = harness().started()
        val item = vm.top
        assertNull(vm.decide(item, DeckAction.Album))
        assertSame(item, vm.albumFor)
        assertEquals(item, vm.top)
        assertFalse(vm.canUndo)
        vm.pickAlbum("Pictures/Trips/")!!.join()
        assertNull(vm.albumFor)
        assertEquals(mapOf(item.key to DeckDecision.Album), decisions())
        assertEquals(SwipeRecord(item.key, SwipeDecision.AddedToAlbum, "Pictures/Trips/", 1_000), h.record(item.key))
        val move = h.moves.get(item.key)!!
        assertEquals(MoveState.Queued, move.state)
        assertEquals("DCIM/Camera/" to "Pictures/Trips/", move.fromRelativePath to move.toRelativePath)
        assertEquals(vm.sessionId, move.sessionId)
        assertEquals(keys.drop(1), vm.upcoming!!.map { it.item.key })
    }

    @Test
    fun aFileAlreadyInTheFolderQueuesNoMoveButCountsAsOrganized() = runTest {
        val vm = harness().started()
        val item = vm.top
        vm.file("DCIM/Camera/")
        assertNull(h.moves.get(item.key))
        assertEquals(SwipeDecision.AddedToAlbum, h.record(item.key)!!.decision)
    }

    @Test
    fun dismissingThePickerKeepsTheCardOnTopAndWritesNothing() = runTest {
        val vm = harness().started()
        val item = vm.top
        vm.decide(item, DeckAction.Album)
        vm.dismissAlbum()
        vm.idle()
        assertEquals(item, vm.top)
        assertEquals(0, vm.passed)
        assertTrue(decisions().isEmpty())
        assertTrue(vm.canUndo.not())
    }

    @Test
    fun anUnsavedDeckWritesSwipeRecordsButNoDeckRow() = runTest {
        val vm = harness().session(SwipeFilter.Custom("handoff"), deckKey = null, customKeys = { keys }).also { it.idle() }
        vm.swipe(DeckAction.Keep)
        vm.swipe(DeckAction.Delete)
        assertEquals(listOf(keys[0]), h.deck.swipedKeys())
        assertTrue(h.deck.allMarked().first().isEmpty())
        assertEquals(listOf(keys[1]), vm.pending)
    }

    // Undo (PRD §2.7)

    @Test
    fun undoOfAMarkUnmarksAndBringsTheCardBack() = runTest {
        val vm = harness().started()
        vm.swipe(DeckAction.Delete)
        vm.undoNow()
        assertTrue(vm.pending.isEmpty())
        assertTrue(decisions().isEmpty())
        assertEquals(keys, vm.upcoming!!.map { it.item.key })
        assertEquals(0, vm.passed)
        assertTrue(vm.history.isEmpty())
    }

    @Test
    fun undoOfAKeepOrASkipDeletesTheRecordAndTheDeckRow() = runTest {
        val vm = harness().started()
        vm.swipe(DeckAction.Keep)
        vm.swipe(DeckAction.Skip)
        vm.undoNow()
        vm.undoNow()
        assertTrue(decisions().isEmpty())
        assertTrue(h.deck.swipedKeys().isEmpty())
        assertEquals(keys, vm.upcoming!!.map { it.item.key })
    }

    @Test
    fun undoOfAQueuedAlbumDeletesTheMoveTheRecordAndTheDeckRowWithNoConsent() = runTest {
        val vm = harness().started()
        val item = vm.top
        vm.file("Pictures/Trips/")
        vm.undoNow()
        assertNull(h.moves.get(item.key))
        assertNull(h.record(item.key))
        assertTrue(decisions().isEmpty())
        assertEquals(item, vm.top)
        assertTrue(h.mutations.calls.isEmpty())
    }

    @Test
    fun undoOfAnAppliedAlbumMovesTheFileBack() = runTest {
        val vm = harness().started()
        val item = vm.top
        vm.file("Pictures/Trips/")
        h.moves.markApplied(item.key, 2_000)
        h.mutations.moveResult = MutationResult(setOf(item.key), setOf(item.key), declined = false)
        vm.undoNow()
        assertEquals(listOf<Call>(Call.ReverseMoves(setOf(item.key))), h.mutations.calls)
        assertNull(h.record(item.key))
        assertTrue(decisions().isEmpty())
        assertEquals(item, vm.top)
    }

    @Test
    fun aDeclinedMoveBackKeepsTheEntryAndSaysSo() = runTest {
        val vm = harness().started()
        val item = vm.top
        vm.file("Pictures/Trips/")
        h.moves.markApplied(item.key, 2_000)
        h.mutations.moveResult = MutationResult(setOf(item.key), emptySet(), declined = true)
        vm.undoNow()
        assertSame(SessionNotice.MoveBackCancelled, vm.notice)
        assertEquals(listOf(UndoStep(item.key, DeckDecision.Album)), vm.history)
        assertEquals(mapOf(item.key to DeckDecision.Album), decisions())
        assertEquals(keys.drop(1), vm.upcoming!!.map { it.item.key })
        assertFalse(vm.reversing)
        assertTrue(vm.canUndo)
    }

    @Test
    fun undoOfAFailedMoveDeletesItsRowWithNoConsent() = runTest {
        val vm = harness().started()
        val item = vm.top
        vm.file("Pictures/Trips/")
        h.moves.markFailed(item.key)
        vm.undoNow()
        assertNull(h.moves.get(item.key))
        assertTrue(h.mutations.calls.isEmpty())
        assertEquals(item, vm.top)
    }

    @Test
    fun undoIsBlockedWhileThePickerIsOpen() = runTest {
        val vm = harness().started()
        vm.swipe(DeckAction.Keep)
        vm.decide(vm.top, DeckAction.Album)
        assertNull(vm.undo())
        assertEquals(1, vm.history.size)
    }

    @Test
    fun undoIsBlockedDuringACommit() = runTest {
        val vm = harness().started()
        vm.swipe(DeckAction.Delete)
        val commit = vm.commit()!!
        assertTrue(vm.committing)
        assertNull(vm.undo())
        commit.join()
        assertFalse(vm.committing)
    }

    @Test
    fun undoIsBlockedWhileAnotherUndoRuns() = runTest {
        val vm = harness().started()
        vm.swipe(DeckAction.Keep)
        vm.file("Pictures/Trips/")
        val first = vm.undo()!!
        assertNull(vm.undo())
        first.join()
        assertEquals(listOf(UndoStep(keys[0], DeckDecision.Keep)), vm.history)
    }

    // Commit (PRD §2.5 steps 4, 5) and the safety contract

    @Test
    fun safe03_nothingReachesTheTrashBeforeTheConfirm() = runTest {
        val vm = harness().started()
        repeat(3) { vm.swipe(DeckAction.Delete) }
        vm.swipe(DeckAction.Keep)
        vm.back()
        assertEquals(ExitReason.Back, vm.exitDialog)
        vm.cancelExit()
        vm.idle()
        assertTrue(h.mutations.calls.none { it is Call.Trash })
        vm.commit()!!.join()
        assertEquals(Call.Trash(keys.take(3).toSet()), h.mutations.calls.first())
    }

    @Test
    fun aCommitTrashesThenAppliesTheSessionMovesAndClearsTheMarks() = runTest {
        val vm = harness().started()
        vm.swipe(DeckAction.Delete)
        vm.file("Pictures/Trips/")
        vm.commit()!!.join()
        assertEquals(listOf(Call.Trash(setOf(keys[0])), Call.ApplyMoves(vm.sessionId)), h.mutations.calls)
        assertTrue(vm.pending.isEmpty())
        assertEquals(mapOf(keys[1] to DeckDecision.Album), decisions())
        val event = h.ledger.events.value.single()
        assertEquals(CleanupKind.Swipe to 1, event.kind to event.itemCount)
        val notice = vm.notice as SessionNotice.Deleted
        assertEquals(listOf(keys[0]), notice.outcome.notice!!.items.map { it.key })
    }

    @Test
    fun aFileChangedSinceItsMarkIsNotSentAndLosesItsMark() = runTest {
        val vm = harness().started()
        vm.swipe(DeckAction.Delete)
        vm.swipe(DeckAction.Delete)
        h.media.library = h.media.library.map { if (it.key == keys[0]) it.copy(sizeBytes = 5) else it }
        vm.commit()!!.join()
        assertEquals(Call.Trash(setOf(keys[1])), h.mutations.calls.first())
        assertTrue(vm.pending.isEmpty())
        assertTrue(decisions().isEmpty())
        assertEquals(1, (vm.notice as SessionNotice.Deleted).changed)
    }

    @Test
    fun aKeepInAnotherDeckClearsTheMarkBeforeTheCommit() = runTest {
        val vm = harness().started()
        vm.swipe(DeckAction.Delete)
        vm.swipe(DeckAction.Delete)
        h.deck.record("screenshots", AssetFingerprint.of(library[0]), DeckDecision.Keep, null, "DCIM/Camera/", "other", 5)
        vm.commit()!!.join()
        assertEquals(Call.Trash(setOf(keys[1])), h.mutations.calls.first())
    }

    @Test
    fun aGoneFileLosesItsMarkUnderFullAccessOnly() = runTest {
        val vm = harness().started()
        vm.swipe(DeckAction.Delete)
        h.media.library = h.media.library.drop(1)
        h.access.current.value = h.access.current.value.copy(media = MediaAccess.Partial)
        vm.commit()!!.join()
        assertEquals(listOf(keys[0]), vm.pending)
        h.access.current.value = h.access.current.value.copy(media = MediaAccess.Full)
        vm.commit()!!.join()
        assertTrue(vm.pending.isEmpty())
        assertTrue(decisions().isEmpty())
        assertTrue(h.mutations.calls.none { it is Call.Trash })
    }

    @Test
    fun unavailableMediaLookupPreservesMarksAndSendsNothingUntilRetry() = runTest {
        val vm = harness().started()
        vm.swipe(DeckAction.Delete)
        h.media.reconciliationUnavailable = true
        vm.commit()!!.join()
        assertTrue(vm.deletionLookupUnavailable)
        assertEquals(listOf(keys[0]), vm.pending)
        assertEquals(mapOf(keys[0] to DeckDecision.Marked), decisions())
        assertTrue(h.mutations.calls.isEmpty())
        h.media.reconciliationUnavailable = false
        vm.commit()!!.join()
        assertFalse(vm.deletionLookupUnavailable)
        assertEquals(Call.Trash(setOf(keys[0])), h.mutations.calls.first())
        assertTrue(vm.pending.isEmpty())
    }

    @Test
    fun safe08_aDeclineKeepsEveryMark() = runTest {
        val vm = harness().started()
        repeat(3) { vm.swipe(DeckAction.Delete) }
        h.mutations.declined = true
        vm.commit()!!.join()
        assertEquals(keys.take(3), vm.pending)
        assertEquals(keys.take(3).toSet(), h.deck.markedKeys("allMedia").toSet())
        assertTrue(h.ledger.events.value.isEmpty())
        assertEquals(DeleteOutcome.Message.NothingDeleted, (vm.notice as SessionNotice.Deleted).outcome.message)
    }

    @Test
    fun safe09_aPartialResultCreditsTheEarlierPartAndKeepsTheRestMarked() = runTest {
        val vm = harness().started()
        repeat(4) { vm.swipe(DeckAction.Delete) }
        h.mutations.affected = { it.intersect(keys.take(2).toSet()) }
        vm.commit()!!.join()
        assertEquals(keys.drop(2), vm.pending)
        assertEquals(keys.drop(2).toSet(), h.deck.markedKeys("allMedia").toSet())
        assertEquals(2, h.ledger.events.value.single().itemCount)
        h.mutations.affected = { it }
        vm.commit()!!.join()
        assertEquals(Call.Trash(keys.drop(2).toSet()), h.mutations.calls.filterIsInstance<Call.Trash>().last())
    }

    @Test
    fun anErrorShowsTheDeletionErrorAndKeepsTheMarks() = runTest {
        harness().started().swipe(DeckAction.Delete)
        val failing = object : MediaMutations by h.mutations {
            override suspend fun trash(items: Collection<MediaItem>) =
                MutationResult(items.map { it.key }.toSet(), emptySet(), declined = false, error = IllegalStateException("Disk full"))
        }
        val vm = SwipeSessionViewModel(
            SavedStateHandle(), SwipeFilter.AllMedia, "allMedia", h.media, h.deck, h.moves, failing,
            CleanupDeleteFlow(h.media, h.access, failing, h.ledger), h.access, h.preferences, backgroundScope,
        )
        vm.idle()
        vm.commit()!!.join()
        assertEquals("Disk full", vm.deletionError)
        assertEquals(listOf(keys[0]), vm.pending)
        assertEquals(listOf(keys[0]), h.deck.markedKeys("allMedia"))
        vm.dismissError()
        assertNull(vm.deletionError)
    }

    @Test
    fun keepAllAfterAnErrorClearsTheDeletionError() = runTest {
        harness().started().swipe(DeckAction.Delete)
        val failing = object : MediaMutations by h.mutations {
            override suspend fun trash(items: Collection<MediaItem>) =
                MutationResult(items.map { it.key }.toSet(), emptySet(), declined = false, error = IllegalStateException("Disk full"))
        }
        val vm = SwipeSessionViewModel(
            SavedStateHandle(), SwipeFilter.AllMedia, "allMedia", h.media, h.deck, h.moves, failing,
            CleanupDeleteFlow(h.media, h.access, failing, h.ledger), h.access, h.preferences, backgroundScope,
        )
        vm.idle()
        vm.commit()!!.join()
        assertEquals("Disk full", vm.deletionError)
        vm.discardMarks()
        assertTrue(vm.pending.isEmpty())
        assertNull(vm.deletionError)
        assertFalse(vm.deletionLookupUnavailable)
    }

    @Test
    fun safe13_aNewViewModelOnTheSameStateHasTheSameMarksUndoAndPosition() = runTest {
        val handle = SavedStateHandle()
        val first = harness().started(handle = handle)
        first.swipe(DeckAction.Delete)
        first.swipe(DeckAction.Keep)
        first.swipe(DeckAction.Delete)
        val second = h.started(handle = handle.restored())
        assertEquals(first.sessionId, second.sessionId)
        assertEquals(listOf(keys[0], keys[2]), second.pending)
        assertEquals(first.history, second.history)
        assertEquals(3, second.passed)
        assertEquals(listOf(keys[3]), second.upcoming!!.map { it.item.key })
        second.undoNow()
        assertEquals(listOf(keys[0]), second.pending)
        assertEquals(keys[2], second.top.key)
    }

    @Test
    fun safe16_undoOfATrashedMarkDropsTheStepAndSaysWhy() = runTest {
        val vm = harness().started()
        vm.swipe(DeckAction.Delete)
        vm.commit()!!.join()
        val before = vm.upcoming
        assertNull(vm.undo())
        assertSame(SessionNotice.CantUndo, vm.notice)
        assertTrue(vm.history.isEmpty())
        assertEquals(before, vm.upcoming)
        assertEquals(1, vm.passed)
    }

    @Test
    fun safe20_restoreSendsExactlyTheLastBatch() = runTest {
        val vm = harness().started()
        vm.swipe(DeckAction.Delete)
        vm.commit()!!.join()
        vm.swipe(DeckAction.Delete)
        vm.commit()!!.join()
        val batch = (vm.notice as SessionNotice.Deleted).outcome.notice!!
        vm.restore(batch).join()
        assertEquals(Call.Restore(setOf(keys[1])), h.mutations.calls.last())
    }

    // Exit (PRD §2.5 steps 3, 6, 7)

    @Test
    fun exitWithNoMarksLeavesAndAppliesTheMoves() = runTest {
        val vm = harness().started()
        vm.file("Pictures/Trips/")
        vm.requestExit()
        vm.idle()
        assertEquals(ExitTarget.Home, vm.exitTo)
        assertNull(vm.exitDialog)
        assertEquals(listOf<Call>(Call.ApplyMoves(vm.sessionId)), h.mutations.calls)
    }

    @Test
    fun keepAllItemsClearsTheMarksAndLeaves() = runTest {
        val vm = harness().started()
        vm.swipe(DeckAction.Delete)
        vm.swipe(DeckAction.Delete)
        vm.requestExit()
        vm.keepAll()
        vm.idle()
        assertEquals(ExitTarget.Home, vm.exitTo)
        assertTrue(h.deck.markedKeys("allMedia").isEmpty())
        assertTrue(h.mutations.calls.none { it is Call.Trash })
    }

    @Test
    fun aCommitThatLeavesAppliesTheMovesOnce() = runTest {
        val vm = harness().started()
        vm.swipe(DeckAction.Delete)
        vm.file("Pictures/Trips/")
        vm.finish(ExitTarget.Cleanup)
        assertEquals(ExitReason.Cleanup, vm.exitDialog)
        vm.commit()!!.join()
        vm.idle()
        assertEquals(ExitTarget.Cleanup, vm.exitTo)
        assertEquals(listOf(Call.Trash(setOf(keys[0])), Call.ApplyMoves(vm.sessionId)), h.mutations.calls)
    }

    @Test
    fun keepForLaterLeavesTheMarksInTheSavedDeck() = runTest {
        val vm = harness().started()
        vm.swipe(DeckAction.Delete)
        vm.requestExit()
        vm.keepForLater()
        vm.idle()
        assertEquals(ExitTarget.Home, vm.exitTo)
        assertEquals(listOf(keys[0]), h.deck.markedKeys("allMedia"))
    }

    @Test
    fun anUnsavedDeckOffersNoKeepForLater() = runTest {
        val vm = harness().session(SwipeFilter.Custom("handoff"), deckKey = null, customKeys = { keys }).also { it.idle() }
        vm.swipe(DeckAction.Delete)
        vm.requestExit()
        vm.keepForLater()
        assertNull(vm.exitTo)
    }

    // Zoom tip

    @Test
    fun theZoomTipIsSavedAsSeenOnce() = runTest {
        val vm = harness().started()
        assertEquals(false, vm.settings.first { it != null }!!.hasSeenZoomHint)
        vm.zoomHintShown()
        vm.settings.first { it?.hasSeenZoomHint == true }
        assertEquals(true, h.started().settings.first { it != null }!!.hasSeenZoomHint)
    }

    // Review reason (PRD §2.10)

    @Test
    fun theReviewReasonComes300MsAfterACardReachesTheTopAndNeverForAFavorite() = runTest {
        val asked = mutableListOf<String>()
        val favorite = mediaItem(9, dateTakenMs = 1, isFavorite = true)
        val h = SessionHarness(backgroundScope, library.take(1) + favorite, temp.newFolder()).also { h = it }
        val vm = h.session(reviewReason = { asked += it.key; "Blurry" })
        vm.idle()
        runCurrent()
        advanceTimeBy(299)
        assertNull(vm.reason)
        advanceTimeBy(2)
        assertEquals("Blurry", vm.reason)
        vm.swipe(DeckAction.Keep)
        advanceTimeBy(1_000)
        assertNull(vm.reason)
        assertEquals(listOf(keys[0]), asked)
    }

    @Test
    fun aCardThatLeavesBefore300MsIsNotAnalyzed() = runTest {
        val asked = mutableListOf<String>()
        val vm = harness().session(reviewReason = { asked += it.key; null })
        vm.idle()
        vm.swipe(DeckAction.Keep)
        advanceTimeBy(301)
        assertEquals(listOf(keys[1]), asked)
    }
}
