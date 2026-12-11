package com.sakshammittal.tidybyte.core.media.move

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sakshammittal.tidybyte.core.data.db.MoveState
import com.sakshammittal.tidybyte.core.media.api.AccessState
import com.sakshammittal.tidybyte.core.media.api.MediaAccess
import com.sakshammittal.tidybyte.fakes.mediaItem
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** AND-05: apply and reverse of the folder-move queue (PRD §2.6, §2.7, SP3). */
@RunWith(AndroidJUnit4::class)
class MoveApplyTest {
    private val h = MoveHarness()
    private val trips = "Pictures/Trips/"

    @After
    fun tearDown() = h.close()

    @Test
    fun applySendsOneWriteRequestAndMarksEachRowApplied() = runTest {
        val items = h.library(3)
        h.file(items)
        val result = h.engine.applyPendingMoves()
        assertEquals(listOf(items.map { it.key }), h.requests)
        assertEquals(items.map { it.key }.toSet(), result.affected)
        assertFalse(result.declined)
        items.forEach {
            assertEquals(trips, h.pathOf(it))
            assertEquals(MoveState.Applied, h.stateOf(it))
            assertNotNull(h.row(it)!!.appliedAt)
        }
    }

    /** SAFE-14: a key whose file changed since it was filed loses its row, is not sent and is not requested. */
    @Test
    fun safe14_fingerprintMismatchIsDroppedAndNotSent() = runTest {
        val items = h.library(3)
        h.file(items)
        val changed = items[1].copy(sizeBytes = 5)
        h.media.library = h.media.library.map { if (it.key == changed.key) changed else it }
        val result = h.engine.applyPendingMoves()
        assertEquals(listOf(listOf(items[0].key, items[2].key)), h.requests)
        assertNull(h.row(items[1]))
        assertFalse(items[1].key in result.requested)
        assertEquals(setOf(items[1].key), result.dropped)
        assertEquals("DCIM/Camera/", h.pathOf(items[1]))
    }

    /** SAFE-14: a declined consent keeps the queue and moves nothing. */
    @Test
    fun safe14_declineKeepsRowsQueued() = runTest {
        val items = h.library(2)
        h.file(items)
        h.answer = { false }
        val result = h.engine.applyPendingMoves()
        assertTrue(result.declined)
        assertTrue(result.affected.isEmpty())
        items.forEach {
            assertEquals(MoveState.Queued, h.stateOf(it))
            assertEquals("DCIM/Camera/", h.pathOf(it))
        }
    }

    /** SAFE-14, SP1: 2,001 rows go out as 2,000 and 1. A decline on chunk 2 keeps chunk 1 applied and the last row queued. */
    @Test
    fun safe14_twoChunksAndDeclineOnSecondKeepsFirst() = runTest {
        val items = h.library(2001)
        h.file(items)
        h.answer = { it == 0 }
        val result = h.engine.applyPendingMoves()
        assertEquals(listOf(2000, 1), h.requests.map { it.size })
        assertTrue(result.declined)
        assertEquals(2000, result.affected.size)
        assertEquals(MoveState.Applied, h.stateOf(items.first()))
        assertEquals(MoveState.Queued, h.stateOf(items.last()))
        assertEquals("DCIM/Camera/", h.pathOf(items.last()))
    }

    @Test
    fun aReusedIdWhileConsentIsOpenIsNeverRelocated() = runTest {
        val items = h.library(2)
        h.file(items)
        h.answer = {
            h.media.library = h.media.library.map { if (it.key == items[0].key) it.copy(sizeBytes = 5) else it }
            true
        }
        val result = h.engine.applyPendingMoves()
        assertEquals(setOf(items[1].key), result.affected)
        assertEquals(MoveState.Queued, h.stateOf(items[0]))
        assertEquals("DCIM/Camera/", h.pathOf(items[0]))
        assertEquals(trips, h.pathOf(items[1]))
    }

    @Test
    fun aStaleSecondChunkGetsNoWriteRequest() = runTest {
        val items = h.library(2001)
        h.file(items)
        h.answer = {
            h.media.library = h.media.library.map {
                if (it.key == items.last().key) it.copy(generationModified = it.generationModified + 1) else it
            }
            true
        }
        val result = h.engine.applyPendingMoves()
        assertEquals(listOf(2000), h.requests.map { it.size })
        assertEquals(2000, result.affected.size)
        assertEquals(MoveState.Queued, h.stateOf(items.last()))
        assertEquals("DCIM/Camera/", h.pathOf(items.last()))
    }

    @Test
    fun removingTheQueuedMoveDuringConsentDoesNotMoveTheFile() = runTest {
        val item = h.library(1).single()
        h.file(listOf(item))
        h.answer = {
            kotlinx.coroutines.runBlocking { h.db.moves().deleteQueued(item.key) }
            true
        }
        assertTrue(h.engine.applyPendingMoves().affected.isEmpty())
        assertEquals("DCIM/Camera/", h.pathOf(item))
    }

    /** A file the user already put in the target folder is applied with no request (PRD §2.6). */
    @Test
    fun fileAlreadyInTargetFolderIsAppliedWithNoRequest() = runTest {
        val item = h.library(1).single()
        h.file(listOf(item))
        h.media.library = h.media.library.map { it.copy(relativePath = "pictures/trips/") }
        val result = h.engine.applyPendingMoves()
        assertTrue(h.requests.isEmpty())
        assertEquals(setOf(item.key), result.affected)
        assertEquals(MoveState.Applied, h.stateOf(item))
    }

    @Test
    fun failedUpdateMarksOnlyThatRowFailed() = runTest {
        val items = h.library(3)
        h.file(items)
        h.relocateFails = setOf(items[1].key)
        val result = h.engine.applyPendingMoves()
        assertEquals(setOf(items[1].key), result.failed)
        assertEquals(MoveState.Failed, h.stateOf(items[1]))
        assertEquals(MoveState.Applied, h.stateOf(items[0]))
        assertEquals(MoveState.Applied, h.stateOf(items[2]))
    }

    @Test
    fun applyWithSessionMovesOnlyThatSession() = runTest {
        val mine = h.library(2)
        val other = h.library(1, from = 10)
        h.file(mine, session = "s1")
        h.file(other, session = "s2")
        h.engine.applyPendingMoves("s1")
        assertEquals(listOf(mine.map { it.key }), h.requests)
        assertEquals(MoveState.Queued, h.stateOf(other.single()))
    }

    /** SAFE-17: under partial access an unseen key is not a gone key; it stays queued and is not requested. */
    @Test
    fun safe17_unseenKeyStaysQueuedUnderPartialAccess() = runTest {
        val items = h.library(2)
        h.file(items)
        h.access.current.value = AccessState(MediaAccess.Partial, canManageMedia = false, canNotify = false)
        h.media.library = h.media.library.filter { it.key != items[0].key }
        val result = h.engine.applyPendingMoves()
        assertEquals(MoveState.Queued, h.stateOf(items[0]))
        assertFalse(items[0].key in result.requested)
        assertEquals(listOf(listOf(items[1].key)), h.requests)
    }

    /** Under full access a gone file loses its row, unless its volume is detached (a removed SD card). */
    @Test
    fun goneFileIsDroppedOnlyFromAnAttachedVolume() = runTest {
        val phone = mediaItem(1)
        val card = mediaItem(2, volume = "1234-abcd")
        h.volumes = setOf("external_primary", "1234-abcd")
        h.file(listOf(phone, card))
        h.media.library = emptyList()
        h.volumes = setOf("external_primary")
        val result = h.engine.applyPendingMoves()
        assertEquals(setOf(phone.key), result.dropped)
        assertNull(h.row(phone))
        assertEquals(MoveState.Queued, h.stateOf(card))
        assertTrue(h.requests.isEmpty())
    }

    /** SAFE-14: a failed MediaStore read is an error, not "every file is gone"; every row stays queued. */
    @Test
    fun safe14_failedReadKeepsEveryRowQueued() = runTest {
        val items = h.library(2)
        h.file(items)
        h.media.reconciliationUnavailable = true
        val result = h.engine.applyPendingMoves()
        assertNotNull(result.error)
        assertTrue(result.dropped.isEmpty())
        assertTrue(h.requests.isEmpty())
        items.forEach {
            assertEquals(MoveState.Queued, h.stateOf(it))
            assertEquals("DCIM/Camera/", h.pathOf(it))
        }
    }

    /** SAFE-14: undo after apply sends a new write request and moves the file back; the row goes. */
    @Test
    fun safe14_reverseMoveSendsNewRequestAndReturnsTheFile() = runTest {
        val items = h.library(2)
        h.file(items)
        h.engine.applyPendingMoves()
        val result = h.engine.reverseMoves(listOf(items[0].key))
        assertEquals(listOf(items[0].key), h.requests.last())
        assertEquals(setOf(items[0].key), result.affected)
        assertEquals("DCIM/Camera/", h.pathOf(items[0]))
        assertNull(h.row(items[0]))
        assertEquals(MoveState.Applied, h.stateOf(items[1]))
    }

    /** PRD §2.7: a declined move back changes nothing; the row stays applied. */
    @Test
    fun reverseDeclineChangesNothing() = runTest {
        val item = h.library(1).single()
        h.file(listOf(item))
        h.engine.applyPendingMoves()
        h.answer = { false }
        val result = h.engine.reverseMoves(listOf(item.key))
        assertTrue(result.declined)
        assertEquals(trips, h.pathOf(item))
        assertEquals(MoveState.Applied, h.stateOf(item))
    }

    @Test
    fun reverseIgnoresRowsThatAreNotApplied() = runTest {
        val item = h.library(1).single()
        h.file(listOf(item))
        val result = h.engine.reverseMoves(listOf(item.key))
        assertTrue(result.requested.isEmpty())
        assertTrue(h.requests.isEmpty())
        assertEquals(MoveState.Queued, h.stateOf(item))
    }
}
