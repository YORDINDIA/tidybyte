package com.sakshammittal.tidybyte.core.media.delete

import com.sakshammittal.tidybyte.core.data.api.CleanupKind
import com.sakshammittal.tidybyte.core.data.api.CleanupLedger
import com.sakshammittal.tidybyte.core.media.api.AccessState
import com.sakshammittal.tidybyte.core.media.api.CleanupTool
import com.sakshammittal.tidybyte.core.media.api.MediaAccess
import com.sakshammittal.tidybyte.core.media.api.MediaItem
import com.sakshammittal.tidybyte.core.media.api.MediaMutations
import com.sakshammittal.tidybyte.core.media.api.MutationResult
import com.sakshammittal.tidybyte.fakes.FakeAccessRepository
import com.sakshammittal.tidybyte.fakes.FakeCleanupLedger
import com.sakshammittal.tidybyte.fakes.FakeMediaMutations
import com.sakshammittal.tidybyte.fakes.FakeMediaRepository
import com.sakshammittal.tidybyte.fakes.mediaItem
import java.io.IOException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The Cleanup delete pipeline (PRD §3.0, iOS `CleanupDeletion.swift`) against the fakes. */
class CleanupDeleteFlowTest {
    private val items = (1L..5).map { mediaItem(it, sizeBytes = it * 100) }
    private val media = FakeMediaRepository(items)
    private val access = FakeAccessRepository()
    private val mutations = FakeMediaMutations()
    private val ledger = FakeCleanupLedger()
    private val flow = CleanupDeleteFlow(media, access, mutations, ledger)
    private val kind = CleanupTool.Screenshots.kind

    private fun keys(list: List<MediaItem>) = list.map { it.key }.toSet()

    @Test
    fun everyToolHasItsOwnLedgerKind() {
        CleanupTool.entries.forEach { assertEquals(it, it.kind.tool) }
    }

    /** SAFE-07: 5 requested, 1 vanished, 1 not trashed after the consent: the ledger gets 3 and their sizes. */
    @Test
    fun safe07_ledgerCreditsOnlyConfirmedRemovals() = runTest {
        media.library = items - items[0]
        mutations.affected = { it - items[1].key }
        val outcome = flow.delete(kind, items)
        assertEquals(FakeMediaMutations.Call.Trash(keys(items.drop(1))), mutations.calls.single())
        assertEquals(items.drop(2), outcome.credited)
        assertEquals(setOf(items[0].key), outcome.dropped)
        assertEquals(setOf(items[1].key), outcome.failed)
        val event = ledger.events.value.single()
        assertEquals(CleanupKind.Screenshots, event.kind)
        assertEquals(3, event.itemCount)
        assertEquals(300L + 400 + 500, event.freedBytes)
        assertEquals(DeleteOutcome.Message.SomeFailed, outcome.message)
    }

    /** SAFE-07: a changed file (same key, other fingerprint) is not sent and not credited. */
    @Test
    fun safe07_changedFileIsNotSent() = runTest {
        media.library = items.map { if (it == items[2]) it.copy(sizeBytes = 1) else it }
        val outcome = flow.delete(kind, items)
        val sent = (mutations.calls.single() as FakeMediaMutations.Call.Trash).keys
        assertTrue(items[2].key !in sent)
        assertEquals(setOf(items[2].key), outcome.dropped)
        assertEquals(DeleteOutcome.Message.Dropped, outcome.message)
    }

    /** SAFE-09: a failed re-read under full access drops nothing and sends nothing; every item stays for a retry. */
    @Test
    fun safe09_failedReadKeepsEveryItemMarked() = runTest {
        media.reconciliationUnavailable = true
        val outcome = flow.delete(kind, items)
        assertTrue(mutations.calls.isEmpty())
        assertTrue(outcome.dropped.isEmpty())
        assertEquals(keys(items), outcome.failed)
        assertNotNull(outcome.error)
        assertEquals(DeleteOutcome.Message.SomeFailed, outcome.message)
        assertTrue(ledger.events.value.isEmpty())
    }

    /** SAFE-08: a declined dialog credits nothing, keeps the selection and says "Nothing was deleted." */
    @Test
    fun safe08_userDeclineKeepsSelection() = runTest {
        mutations.declined = true
        val outcome = flow.delete(kind, items)
        assertTrue(outcome.credited.isEmpty())
        assertEquals(keys(items), outcome.failed)
        assertTrue(ledger.events.value.isEmpty())
        assertNull(outcome.notice)
        assertEquals(DeleteOutcome.Message.NothingDeleted, outcome.message)
        assertEquals(keys(items), keys(items) - outcome.credited.map { it.key }.toSet())
    }

    /** SAFE-09: a decline on a later chunk credits the earlier part; only the survivors stay for a retry. */
    @Test
    fun safe09_partialFailureCreditsWhatWasTrashed() = runTest {
        val partial = object : MediaMutations by mutations {
            override suspend fun trash(items: Collection<MediaItem>): MutationResult {
                val sent = items.map { it.key }.toSet()
                return MutationResult(sent, sent.take(2).toSet(), declined = true)
            }
        }
        val outcome = CleanupDeleteFlow(media, access, partial, ledger).delete(kind, items)
        assertEquals(items.take(2), outcome.credited)
        assertEquals(keys(items.drop(2)), outcome.failed)
        assertEquals(DeleteOutcome.Message.SomeFailed, outcome.message)
        assertEquals(2, ledger.events.value.single().itemCount)
        assertEquals(keys(items.drop(2)), keys(items) - outcome.credited.map { it.key }.toSet())
    }

    /** SAFE-09: an exception credits nothing from its chunk and reports the error. */
    @Test
    fun safe09_exceptionCreditsNothingFromItsChunk() = runTest {
        val failing = object : MediaMutations by mutations {
            override suspend fun trash(items: Collection<MediaItem>) =
                MutationResult(items.map { it.key }.toSet(), emptySet(), declined = false, error = IllegalStateException("boom"))
        }
        val outcome = CleanupDeleteFlow(media, access, failing, ledger).delete(kind, items)
        assertTrue(outcome.credited.isEmpty())
        assertNotNull(outcome.error)
        assertEquals(DeleteOutcome.Message.SomeFailed, outcome.message)
        assertTrue(ledger.events.value.isEmpty())
    }

    /** SAFE-19: an unknown size counts as an item and adds no bytes. */
    @Test
    fun safe19_unknownSizeCountsAsItemWithNoBytes() = runTest {
        val unknown = mediaItem(9, sizeBytes = 0)
        media.library = listOf(unknown, items[0])
        flow.delete(kind, listOf(unknown, items[0]))
        val event = ledger.events.value.single()
        assertEquals(2, event.itemCount)
        assertEquals(100L, event.freedBytes)
    }

    /** SAFE-17: under partial access an unseen item is not dropped or credited; it stays marked. */
    @Test
    fun safe17_partialAccessUnseenItemStaysMarked() = runTest {
        access.current.value = AccessState(MediaAccess.Partial, canManageMedia = false, canNotify = false)
        media.library = items - items[0]
        val outcome = flow.delete(kind, items)
        assertTrue(outcome.dropped.isEmpty())
        assertTrue(items[0].key in outcome.failed)
        assertTrue(items[0] !in outcome.credited)
    }

    /** SAFE-20: Restore un-trashes exactly the last credited batch and records it as a restore. */
    @Test
    fun safe20_restoreMatchesTheBatch() = runTest {
        val outcome = flow.delete(kind, items.take(3))
        val notice = checkNotNull(outcome.notice)
        assertEquals(items.take(3), notice.items)
        flow.restore(notice)
        assertEquals(FakeMediaMutations.Call.Restore(keys(items.take(3))), mutations.calls.last())
        assertNull(ledger.lastDeletion.value)
        assertEquals(listOf(3, -3), ledger.events.value.map { it.itemCount })
        assertEquals(CleanupKind.Restored, ledger.events.value.last().kind)
    }

    /** SAFE-20: a snackbar that goes away without Restore stops offering its batch; a newer batch stays offered. */
    @Test
    fun safe20_dismissForgetsOnlyThatBatch() = runTest {
        val first = checkNotNull(flow.delete(kind, items.take(1)).notice)
        val second = checkNotNull(flow.delete(kind, items.drop(1).take(1)).notice)
        flow.dismiss(first)
        assertEquals(second, ledger.lastDeletion.value)
        flow.dismiss(second)
        assertNull(ledger.lastDeletion.value)
    }

    /** The ledger publishes the notice, then fails to save (a full disk). The trash still happened: credit it and offer Restore. */
    private val failingLedger = object : CleanupLedger by ledger {
        override suspend fun record(kind: CleanupKind, itemCount: Int, freedBytes: Long, atMs: Long) =
            throw IOException("disk full")

        override suspend fun recordDeletion(kind: CleanupKind, items: Collection<MediaItem>, atMs: Long, restoreItems: List<MediaItem>) {
            ledger.recordDeletion(kind, items, atMs, restoreItems)
            throw IOException("disk full")
        }
    }

    @Test
    fun aLedgerFailureAfterTheTrashKeepsTheOutcomeAndTheRestore() = runTest {
        val outcome = CleanupDeleteFlow(media, access, mutations, failingLedger).delete(kind, items.take(2))
        assertEquals(items.take(2), outcome.credited)
        assertTrue(outcome.failed.isEmpty())
        assertNull(outcome.message)
        assertEquals(items.take(2), checkNotNull(outcome.notice).items)
    }

    @Test
    fun aLedgerFailureAfterTheRestoreStillReturnsTheResult() = runTest {
        val notice = checkNotNull(flow.delete(kind, items.take(2)).notice)
        val result = CleanupDeleteFlow(media, access, mutations, failingLedger).restore(notice)
        assertEquals(keys(items.take(2)), result.affected)
    }
}
