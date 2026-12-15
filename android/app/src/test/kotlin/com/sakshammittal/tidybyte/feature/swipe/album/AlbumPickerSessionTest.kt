package com.sakshammittal.tidybyte.feature.swipe.album

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sakshammittal.tidybyte.core.data.db.MoveState
import com.sakshammittal.tidybyte.core.media.api.DeckDecision
import com.sakshammittal.tidybyte.core.media.api.MediaRepository
import com.sakshammittal.tidybyte.core.media.api.SwipeDecision
import com.sakshammittal.tidybyte.core.media.api.SwipeFilter
import com.sakshammittal.tidybyte.core.media.api.deckKey
import com.sakshammittal.tidybyte.fakes.FakeMediaMutations.Call
import com.sakshammittal.tidybyte.fakes.mediaItem
import com.sakshammittal.tidybyte.feature.swipe.deck.DeckAction
import com.sakshammittal.tidybyte.feature.swipe.session.SessionHarness
import com.sakshammittal.tidybyte.feature.swipe.session.swipe
import com.sakshammittal.tidybyte.feature.swipe.session.top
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

/** AND-17 on the ViewModel side: the recents, Keep Without Album, SAFE-14 and SWIPE-06 at the picker. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class AlbumPickerSessionTest {
    @get:Rule val temp = TemporaryFolder()

    private lateinit var h: SessionHarness

    @Before fun setUp() = Dispatchers.setMain(StandardTestDispatcher())

    @After fun tearDown() {
        if (::h.isInitialized) h.close()
        Dispatchers.resetMain()
    }

    private fun TestScope.session() = SessionHarness(backgroundScope, (1L..7L).map { mediaItem(it, dateTakenMs = (10 - it) * 1000) }, temp.newFolder())
        .also { h = it }

    @Test
    fun recentsAreNewestFirstWithoutDuplicatesAndCappedAtFive() = runTest {
        val vm = session().started()
        listOf("Pictures/A/", "Pictures/B/", "Pictures/C/", "Pictures/D/", "Pictures/E/", "Pictures/F/", "Pictures/b/").forEach { path ->
            vm.decide(vm.top, DeckAction.Album)
            vm.pickAlbum(path)!!.join()
            // The next pick reads the saved list.
            vm.settings.first { it?.recentAlbumIds?.firstOrNull() == path }
        }
        val recents = h.preferences.settings.first().recentAlbumIds
        assertEquals(listOf("Pictures/b/", "Pictures/F/", "Pictures/E/", "Pictures/D/", "Pictures/C/"), recents)
    }

    @Test
    fun keepWithoutAlbumCountsAsAKeep() = runTest {
        val vm = session().started()
        val item = vm.top
        vm.decide(item, DeckAction.Album)
        vm.keepWithoutAlbum()!!.join()
        assertNull(vm.albumFor)
        assertEquals(1, vm.stats.kept)
        assertEquals(0, vm.stats.filed)
        assertEquals(SwipeDecision.Kept, h.record(item.key)!!.decision)
        assertEquals(DeckDecision.Keep, h.deck.decisions(SwipeFilter.AllMedia.deckKey!!).single().decision)
        assertNull(h.moves.get(item.key))
    }

    @Test
    fun safe14_aPickOnlyQueuesAMoveAndWritesNothingBeforeTheEnd() = runTest {
        val vm = session().started()
        val item = vm.top
        vm.decide(item, DeckAction.Album)
        vm.pickAlbum("Pictures/Trips/")!!.join()
        assertEquals(MoveState.Queued, h.moves.get(item.key)!!.state)
        assertEquals("Pictures/Trips/", h.moves.get(item.key)!!.toRelativePath)
        assertEquals(1, vm.stats.filed)
        assertTrue(h.mutations.calls.isEmpty())
        // Any exit applies the session's moves, once.
        vm.requestExit()
        vm.idle()
        testScheduler.advanceUntilIdle()
        assertEquals(1, h.mutations.calls.filterIsInstance<Call.ApplyMoves>().size)
        assertTrue(h.mutations.calls.none { it is Call.Trash })
    }

    @Test
    fun theFolderListIsReadOncePerLibraryEpoch() = runTest {
        var reads = 0
        val harness = session()
        val counting = object : MediaRepository by harness.media {
            override suspend fun albums() = harness.media.albums().also { reads++ }
        }
        val vm = harness.session(media = counting).also { it.idle() }
        assertNull(vm.albumFolders)
        vm.decide(vm.top, DeckAction.Album)
        testScheduler.advanceUntilIdle()
        assertEquals(emptyList<String>(), vm.albumFolders)
        vm.pickAlbum("Pictures/Trips/")!!.join()
        assertEquals(listOf("Pictures/Trips/"), vm.albumFolders)
        vm.decide(vm.top, DeckAction.Album)
        testScheduler.advanceUntilIdle()
        assertEquals(1, reads)
        vm.dismissAlbum()
        harness.media.emitChange()
        vm.decide(vm.top, DeckAction.Album)
        testScheduler.advanceUntilIdle()
        assertEquals(2, reads)
        assertEquals(listOf("Pictures/Trips/"), vm.albumFolders)
    }

    @Test
    fun pickerCanRetryAnAlbumReadWithoutCommittingTheCard() = runTest {
        val harness = session()
        var reads = 0
        val unavailable = object : MediaRepository by harness.media {
            override suspend fun albums() = if (reads++ == 0) error("Provider unavailable") else harness.media.albums()
        }
        val vm = harness.session(media = unavailable).also { it.idle() }
        val item = vm.top
        vm.decide(item, DeckAction.Album)
        testScheduler.advanceUntilIdle()
        assertTrue(vm.albumReadFailed)
        assertNull(vm.albumFolders)
        vm.retryAlbumFolders()
        testScheduler.advanceUntilIdle()
        assertFalse(vm.albumReadFailed)
        assertEquals(emptyList<String>(), vm.albumFolders)
        assertEquals(item, vm.albumFor)
        assertEquals(2, reads)
        assertTrue(vm.sessionMoves.value.isEmpty())
    }

    @Test
    fun swipe06_undoWaitsWhileThePickerIsOpen() = runTest {
        val vm = session().started()
        vm.swipe(DeckAction.Keep)
        vm.decide(vm.top, DeckAction.Album)
        assertFalse(vm.canUndo)
        assertNull(vm.undo())
        vm.dismissAlbum()
        assertTrue(vm.canUndo)
    }
}
