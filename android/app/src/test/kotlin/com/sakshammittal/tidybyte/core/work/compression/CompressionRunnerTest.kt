package com.sakshammittal.tidybyte.core.work.compression

import android.provider.MediaStore.MediaColumns
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sakshammittal.tidybyte.core.data.api.CleanupKind
import com.sakshammittal.tidybyte.core.data.db.CompressionOutcome.Completed
import com.sakshammittal.tidybyte.core.data.db.CompressionOutcome.Kept
import com.sakshammittal.tidybyte.core.data.db.CompressionOutcome.Pending
import com.sakshammittal.tidybyte.core.data.db.CompressionOutcome.Skipped
import com.sakshammittal.tidybyte.core.data.ledger.RoomCleanupLedger
import com.sakshammittal.tidybyte.core.work.compression.CompressionProgress.Phase
import com.sakshammittal.tidybyte.core.work.compression.CompressionRunner.Start
import com.sakshammittal.tidybyte.fakes.FakeMediaMutations.Call
import com.sakshammittal.tidybyte.fakes.testPreferences
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.annotation.GraphicsMode

/** AND-33 on the Robolectric MediaStore: the real writer, journal and key guard, a fake encoder and a fake consent. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CompressionRunnerTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val f = CompressionFixture()

    @After
    fun tearDown() = f.close()

    private fun copyOf(originalKey: String) = runBlocking { f.rows().single { it.originalKey == originalKey }.replacementKey!! }

    @Test
    fun copiesLargestFirstThenTrashesEveryOriginalInOneConfirm() = runBlocking {
        // 2 and 3 tie on size: the key breaks the tie (COMP-12).
        val items = f.seed(f.photo(1, 500_000), f.photo(2, 900_000, favorite = true), f.photo(3, 900_000), f.photo(4, 700_000))
        val trashCallsAtEncode = mutableListOf<Int>()
        val encoder = FakeEncoder(onEncode = { trashCallsAtEncode += f.mutations.calls.size })
        val runner = f.runner()

        assertEquals(Start.Started, runner.start(items, encoder, replaceOriginals = true))
        f.settle(runner)

        assertEquals(listOf(2L, 3, 4, 1).map { "external_primary:$it" }, encoder.order)
        assertEquals("No trash before the last copy", listOf(0, 0, 0, 0), trashCallsAtEncode)
        assertEquals(listOf(Call.Trash(items.map { it.key }.toSet())), f.mutations.calls)
        assertEquals(1, f.workerStarts)
        assertEquals(items.associate { it.key to Completed }, runner.progress.value.outcomes)
        val rows = f.rows()
        assertTrue(rows.all { it.outcome == Completed && it.saveAttempted && it.deletesOriginal })
        for (item in items) {
            assertEquals(1, f.trashed(item.key))
            val copy = f.repo.items(listOf(copyOf(item.key))).values.single()
            assertEquals("Same folder", item.relativePath, copy.relativePath)
            assertEquals(item.dateTakenMs, copy.dateTakenMs)
            assertEquals(item.isFavorite, copy.isFavorite)
            assertTrue(copy.sizeBytes < item.sizeBytes)
        }
        assertEquals("Temp files are gone", emptyList<String>(), f.app.cacheDir.list()!!.filter { it.startsWith("compress") })
    }

    /** The reason step 2 does not go through CleanupDeleteFlow: its ledger row would count the bytes twice. */
    @Test
    fun theLedgerCountsACompressionOnceFromTheJournal() = runBlocking {
        val items = f.seed(f.photo(1))
        val runner = f.runner()
        runner.start(items, FakeEncoder(), replaceOriginals = true)
        f.settle(runner)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val ledger = RoomCleanupLedger(f.db.ledger(), f.db.compression(), testPreferences(tmp.root, scope))
            val saved = f.rows().single().savedBytes
            assertTrue(saved > 0)
            assertEquals(saved, ledger.summary.first().lifetimeFreedBytes)
            // What CleanupDeleteFlow.delete would add on top: the full original size, a second time.
            ledger.recordDeletion(CleanupKind.PhotoCompression, items)
            assertEquals(saved + items.single().sizeBytes, ledger.summary.first { it.lifetimeFreedBytes != saved }.lifetimeFreedBytes)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun aCopyThatIsNotSmallerIsNeverSaved() = runBlocking {
        // SAFE-10: a 500-byte original cannot be beaten by a 1 KB JPEG. Size unknown (0) is never beaten either.
        val items = f.seed(f.photo(1, sizeBytes = 500), f.photo(2, sizeBytes = 0))
        val runner = f.runner()
        runner.start(items, FakeEncoder(), replaceOriginals = true)
        f.settle(runner)

        assertEquals(listOf(Skipped, Skipped), f.rows().map { it.outcome })
        assertTrue(f.rows().none { it.saveAttempted || it.replacementKey != null })
        assertEquals("No copy was inserted", items.map { it.key }.toSet(), f.store.files.keys)
        assertEquals(emptyList<Call>(), f.mutations.calls)
        assertEquals(emptyList<String>(), f.app.cacheDir.list()!!.filter { it.startsWith("compress") })
    }

    @Test
    fun copyOnlyKeepsEveryOriginalWithoutAConfirm() = runBlocking {
        val items = f.seed(f.photo(1), f.photo(2))
        val runner = f.runner()
        runner.start(items, FakeEncoder(), replaceOriginals = false)
        f.settle(runner)

        assertEquals(listOf(Kept, Kept), f.rows().map { it.outcome })
        assertTrue(f.rows().none { it.deletesOriginal })
        assertEquals(emptyList<Call>(), f.mutations.calls)
        items.forEach { assertEquals(0, f.trashed(it.key)) }
        assertEquals("Copy only is not a kept-originals case", emptyList<Any>(), runner.keptOriginals())
    }

    @Test
    fun refusesUnderTwiceTheSelectedSize() = runBlocking {
        // SAFE-18: 2 x (1 MB + 2 MB) = 6 MB.
        val items = f.seed(f.photo(1, 1_000_000), f.photo(2, 2_000_000))
        val runner = f.runner()
        f.freeBytes = 5_999_999
        assertEquals(Start.NotEnoughSpace, runner.start(items, FakeEncoder(), replaceOriginals = true))
        assertEquals(emptyList<Any>(), f.rows())
        assertEquals(0, f.workerStarts)

        f.freeBytes = 6_000_000
        assertEquals(Start.Started, runner.start(items, FakeEncoder(), replaceOriginals = true))
        f.settle(runner)
        assertEquals(2, f.rows().size)
    }

    @Test
    fun startsOnlyOnScreenAndOneBatchAtATime() = runBlocking {
        val items = f.seed(f.photo(1))
        val runner = f.runner()
        f.visible.value = false
        assertEquals(Start.NotVisible, runner.start(items, FakeEncoder(), replaceOriginals = true))

        f.visible.value = true
        val hold = CompletableDeferred<Unit>()
        assertEquals(Start.Started, runner.start(items, FakeEncoder(onEncode = { runBlocking { hold.await() } }), replaceOriginals = true))
        assertEquals(Start.Busy, runner.start(items, FakeEncoder(), replaceOriginals = true))
        // Reconcile waits for the batch: its live row is Pending, not a crashed one.
        withTimeout(5_000) { while (f.rows().isEmpty()) kotlinx.coroutines.delay(10) }
        runner.reconcile()
        assertEquals(listOf(Pending), f.rows().map { it.outcome })
        hold.complete(Unit)
        f.settle(runner)
        assertEquals(listOf(Completed), f.rows().map { it.outcome })
    }

    @Test
    fun theOriginalsWaitForTheAppOnScreen() = runBlocking {
        val items = f.seed(f.photo(1), f.photo(2))
        val runner = f.runner()
        // The app goes to the background during step 1.
        runner.start(items, FakeEncoder(onEncode = { f.visible.value = false }), replaceOriginals = true)
        withTimeout(10_000) { runner.progress.first { it.phase == Phase.Confirming } }
        kotlinx.coroutines.delay(200)
        assertEquals(emptyList<Call>(), f.mutations.calls)
        f.visible.value = true
        f.settle(runner)
        assertEquals(1, f.mutations.calls.size)
    }

    @Test
    fun theAppsOwnCopiesAreNeverCompressed() = runBlocking {
        val items = f.seed(f.photo(1))
        val runner = f.runner()
        runner.start(items, FakeEncoder(), replaceOriginals = false)
        f.settle(runner)
        val copyKey = copyOf(items.single().key)
        assertEquals(setOf(copyKey), runner.ownCopies())

        val copy = f.repo.items(listOf(copyKey)).values.single()
        val encoder = FakeEncoder()
        runner.start(listOf(copy), encoder, replaceOriginals = false)
        f.settle(runner)
        assertEquals(emptyList<String>(), encoder.order)
        assertEquals(0, runner.progress.value.total)
    }

    @Test
    fun aDeclineKeepsEveryOriginalAndEveryCopyThenTryAgainTrashesThem() = runBlocking {
        val items = f.seed(f.photo(1), f.photo(2))
        val runner = f.runner()
        f.mutations.declined = true
        runner.start(items, FakeEncoder(), replaceOriginals = true)
        f.settle(runner)

        assertEquals(listOf(Kept, Kept), f.rows().map { it.outcome })
        items.forEach {
            assertEquals("Original present", 0, f.trashed(it.key))
            assertEquals("Copy present", 0, f.trashed(copyOf(it.key)))
        }
        val kept = runner.keptOriginals()
        assertEquals(items.map { it.key }.toSet(), kept.map { it.originalKey }.toSet())

        // Try Again, with consent this time.
        f.mutations.declined = false
        assertEquals(Start.Started, runner.trashOriginals(kept))
        f.settle(runner)
        assertEquals(listOf(Completed, Completed), f.rows().map { it.outcome })
        items.forEach { assertEquals(1, f.trashed(it.key)) }
        assertEquals(emptyList<Any>(), runner.keptOriginals())
    }

    @Test
    fun removeCopiesKeepsTheOriginals() = runBlocking {
        val items = f.seed(f.photo(1))
        val runner = f.runner()
        f.mutations.declined = true
        runner.start(items, FakeEncoder(), replaceOriginals = true)
        f.settle(runner)

        f.mutations.declined = false
        runner.removeCopies(runner.keptOriginals())
        f.settle(runner)
        val key = items.single().key
        assertEquals(listOf(Call.Trash(setOf(key)), Call.Trash(setOf(copyOf(key)))), f.mutations.calls)
        assertEquals(0, f.trashed(key))
        assertEquals(1, f.trashed(copyOf(key)))
        assertEquals(listOf(Skipped), f.rows().map { it.outcome })
    }

    @Test
    fun anOriginalThatChangedSinceItWasJournaledIsNeverTrashed() = runBlocking {
        val items = f.seed(f.photo(1), f.photo(2))
        val runner = f.runner()
        // While step 1 runs, item 1 is edited elsewhere: its size no longer matches its fingerprint.
        runner.start(items, FakeEncoder(onEncode = { f.store.set(listOf(items[0].key), MediaColumns.SIZE, 1_234) }), replaceOriginals = true)
        f.settle(runner)
        assertEquals(listOf(Call.Trash(setOf(items[1].key))), f.mutations.calls)
        assertEquals(mapOf(items[0].key to Kept, items[1].key to Completed), runner.progress.value.outcomes)
        assertEquals(0, f.trashed(items[0].key))
    }

    @Test
    fun theProgressCountsEachStep() {
        val progress = CompressionProgress(Phase.Copying, total = 3, replaceOriginals = true, outcomes = mapOf("a" to Pending, "b" to Skipped))
        assertEquals(2, progress.done)
        assertEquals(1, progress.count(Skipped))
        assertTrue(progress.running)
    }
}
