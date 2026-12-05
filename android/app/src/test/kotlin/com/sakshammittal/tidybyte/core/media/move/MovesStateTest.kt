package com.sakshammittal.tidybyte.core.media.move

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sakshammittal.tidybyte.core.data.db.MoveState
import com.sakshammittal.tidybyte.core.data.db.SwipeRecord
import com.sakshammittal.tidybyte.core.media.api.SwipeDecision
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** AND-05: the "N moves waiting" banner state (PRD §2.6). */
@RunWith(AndroidJUnit4::class)
class MovesStateTest {
    private val h = MoveHarness()

    @After
    fun tearDown() = h.close()

    @Test
    fun countsFollowTheQueuedAndFailedRows() = runTest {
        val items = h.library(3)
        h.file(items)
        assertEquals(3, h.state.queuedCount.first())
        h.relocateFails = setOf(items[0].key)
        h.state.applyAll()
        assertEquals(0, h.state.queuedCount.first())
        assertEquals(1, h.state.failedCount.first())
    }

    /** SAFE-14: the dropped keys reach the banner for the "changed since you filed them" notice. */
    @Test
    fun applyAllCountsTheDroppedRows() = runTest {
        val items = h.library(3)
        h.file(items)
        h.media.library = h.media.library.map { if (it.key == items[2].key) it.copy(displayName = "edited.jpg") else it }
        val result = h.state.applyAll()
        assertEquals(setOf(items[2].key), result.dropped)
        assertEquals(2, result.affected.size)
    }

    @Test
    fun retryFailedRequeuesAndAppliesAgain() = runTest {
        val item = h.library(1).single()
        h.file(listOf(item))
        h.relocateFails = setOf(item.key)
        h.state.applyAll()
        assertEquals(MoveState.Failed, h.stateOf(item))
        h.relocateFails = emptySet()
        val result = h.state.retryFailed()
        assertEquals(setOf(item.key), result.affected)
        assertEquals(MoveState.Applied, h.stateOf(item))
        assertEquals(0, h.state.failedCount.first())
    }

    /** Discard forgets the queued album decisions (record, deck entry, move) and leaves applied moves and files alone. */
    @Test
    fun discardAllForgetsOnlyTheQueuedDecisions() = runTest {
        val applied = h.library(1).single()
        h.file(listOf(applied))
        h.state.applyAll()
        val queued = h.library(2, from = 10)
        h.file(queued, deckKey = "allMedia")
        queued.forEach { h.db.deck().upsertRecord(SwipeRecord(it.key, SwipeDecision.AddedToAlbum, "Pictures/Trips/", 1)) }
        h.state.discardAll()
        queued.forEach {
            assertNull(h.row(it))
            assertEquals("DCIM/Camera/", h.pathOf(it))
        }
        assertEquals(listOf(applied.key), h.db.deck().decisions("allMedia").map { it.assetKey })
        assertTrue(h.db.deck().swipedKeys().none { key -> queued.any { it.key == key } })
        assertEquals(MoveState.Applied, h.stateOf(applied))
        assertEquals(0, h.state.queuedCount.first())
        assertTrue(h.requests.size == 1)
    }
}
