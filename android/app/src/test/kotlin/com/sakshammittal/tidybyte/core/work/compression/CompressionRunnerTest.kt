package com.sakshammittal.tidybyte.core.work.compression

import android.provider.MediaStore.MediaColumns
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sakshammittal.tidybyte.core.data.api.CleanupKind
import com.sakshammittal.tidybyte.core.data.db.CompressionOutcome.Completed
import com.sakshammittal.tidybyte.core.data.db.CompressionOutcome.Failed
import com.sakshammittal.tidybyte.core.data.db.CompressionOutcome.Kept
import com.sakshammittal.tidybyte.core.data.db.CompressionOutcome.Pending
import com.sakshammittal.tidybyte.core.data.db.CompressionOutcome.Skipped
import com.sakshammittal.tidybyte.core.data.ledger.RoomCleanupLedger
import com.sakshammittal.tidybyte.core.work.compression.CompressionProgress.Phase
import com.sakshammittal.tidybyte.core.work.compression.CompressionRunner.Start
import com.sakshammittal.tidybyte.fakes.FakeMediaMutations.Call
import com.sakshammittal.tidybyte.fakes.testPreferences
import java.io.File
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
    fun memoryFallbackCannotEncodeOrRetryACommit() = runBlocking {
        val runner = f.runner(enabled = false)
        val encoder = FakeEncoder()
        val blocked = Start.DatabaseUnavailable
        assertEquals(blocked, runner.start(listOf(f.photo(1)), encoder, replaceOriginals = true))
        assertEquals(blocked, runner.trashOriginals(emptyList()))
        assertEquals(blocked, runner.removeCopies(emptyList()))
        assertEquals(0, f.workerStarts)
        assertTrue(encoder.order.isEmpty())
        assertTrue(f.rows().isEmpty())
    }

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
        // Both versions stay for good: not offered again on the kept-originals list, where Try Again could do nothing.
        assertEquals(false, f.rows().first().deletesOriginal)
        assertEquals(emptyList<Any>(), runner.keptOriginals())
        assertEquals(emptyList<Any>(), f.runner().keptOriginals())
    }

    /** The user removed the original before Try Again: the copy is saved and nothing is credited, so `Kept`, not `Failed`. */
    @Test
    fun anOriginalAlreadyGoneAtTryAgainEndsKeptNotFailed() = runBlocking {
        val item = f.seed(f.photo(1)).single()
        val runner = f.runner()
        f.mutations.declined = true
        runner.start(listOf(item), FakeEncoder(), replaceOriginals = true)
        f.settle(runner)
        val kept = runner.keptOriginals()
        f.store.vanish(listOf(item.key))

        f.mutations.declined = false
        assertEquals(Start.Started, runner.trashOriginals(kept))
        f.settle(runner)
        assertEquals(listOf(Call.Trash(setOf(item.key))), f.mutations.calls) // The earlier decline only.
        assertEquals(listOf(Kept), f.rows().map { it.outcome })
        assertEquals(0L, f.rows().single().savedBytes)
        assertEquals(emptyList<Any>(), runner.keptOriginals())
    }

    /** A copy saved but not read back stays in the library: the app still knows it as its own, never a candidate. */
    @Test
    fun aCopyThatCannotBeReadBackIsStillTheAppsOwn() = runBlocking {
        val item = f.seed(f.photo(1)).single()
        val runner = f.runner()
        // The publish goes through, then the provider answers no query: the read-back finds nothing.
        f.store.onWrite = { if (it == "update") f.store.nullCursor = true }
        runner.start(listOf(item), FakeEncoder(), replaceOriginals = true)
        f.settle(runner)
        f.store.onWrite = {}
        f.store.nullCursor = false

        val copyKey = (f.store.files.keys - item.key).single()
        val row = f.rows().single()
        assertEquals(Failed, row.outcome)
        assertEquals(copyKey, row.replacementKey)
        assertTrue("The history shows a real size", row.compressedSizeBytes > 0)
        assertEquals(setOf(copyKey), runner.ownCopies())
        assertTrue(copyKey in runner.excludedKeys())
        assertEquals(emptyList<Call>(), f.mutations.calls)
        assertEquals(0, f.trashed(item.key))
    }

    /** A temp file that cannot be made fails the item; the row does not show an export after the batch. */
    @Test
    fun aTempFileThatCannotBeMadeFailsTheItem() = runBlocking {
        val items = f.seed(f.photo(1))
        val runner = f.runner(cacheDir = File(tmp.root, "gone"))
        runner.start(items, FakeEncoder(), replaceOriginals = true)
        f.settle(runner)
        assertEquals(listOf(Failed), f.rows().map { it.outcome })
        assertEquals(mapOf(items[0].key to Failed), runner.progress.value.outcomes)
        assertEquals(null, runner.progress.value.current)
        assertEquals(emptyList<Call>(), f.mutations.calls)
    }

    @Test
    fun aReusedReplacementIdIsNeverEnoughToTrashItsOriginal() = runBlocking {
        val items = f.seed(f.photo(1), f.photo(2))
        val runner = f.runner()
        runner.start(items, FakeEncoder(onEncode = { item ->
            if (item.id == 2L) {
                val saved = f.rows().first().replacementKey!!
                // Same URI and same bytes count, but the row is no longer the copy we journaled.
                f.store.set(listOf(saved), MediaColumns.DATE_TAKEN, 42)
            }
        }), replaceOriginals = true)
        f.settle(runner)
        assertEquals(listOf(Call.Trash(setOf(items[1].key))), f.mutations.calls)
        assertEquals(Failed, f.rows().first().outcome)
        assertEquals(0, f.trashed(items[0].key))
    }

    @Test
    fun retryKeepsOriginalWhenReplacementRowHasNoReadableFile() = runBlocking {
        val item = f.seed(f.photo(1)).single()
        val runner = f.runner()
        f.mutations.declined = true
        runner.start(listOf(item), FakeEncoder(), replaceOriginals = true)
        f.settle(runner)
        val kept = runner.keptOriginals()
        assertEquals(1, kept.size)
        val copyKey = kept.single().replacementKey!!
        f.store.files.remove(copyKey)
        assertTrue(copyKey in f.repo.items(listOf(copyKey)))

        f.mutations.declined = false
        assertEquals(Start.Started, runner.trashOriginals(kept))
        f.settle(runner)
        assertEquals(listOf(Call.Trash(setOf(item.key))), f.mutations.calls) // The earlier decline only.
        assertEquals(Failed, f.rows().single().outcome)
        assertEquals(0, f.trashed(item.key))
    }

    @Test
    fun noSavingsAreCreditedWhenCopyDisappearsWhileSystemConfirms() = runBlocking {
        val item = f.seed(f.photo(1)).single()
        val runner = f.runner()
        f.mutations.affected = { keys ->
            f.store.vanish(f.store.files.keys - item.key)
            f.store.set(keys, MediaColumns.IS_TRASHED, 1)
            keys
        }
        runner.start(listOf(item), FakeEncoder(), replaceOriginals = true)
        f.settle(runner)
        assertEquals(1, f.trashed(item.key)) // The OS acted before returning; its trash is reversible.
        assertEquals(Failed, f.rows().single().outcome)
        assertEquals(0L, f.rows().single().savedBytes)
    }

    @Test
    fun staleRemoveCopiesDoesNotTrashTheOnlyRemainingVersion() = runBlocking {
        val item = f.seed(f.photo(1)).single()
        val runner = f.runner()
        f.mutations.declined = true
        runner.start(listOf(item), FakeEncoder(), replaceOriginals = true)
        f.settle(runner)
        val kept = runner.keptOriginals()
        f.store.vanish(listOf(item.key))
        f.mutations.declined = false
        runner.removeCopies(kept)
        f.settle(runner)
        assertEquals(listOf(Call.Trash(setOf(item.key))), f.mutations.calls) // The earlier decline only.
        assertEquals(0, f.trashed(kept.single().replacementKey!!))
    }

    /** W5-A: each row keeps its own preset (iOS `PhotoItem.selectedPreset`); null from the encoder saves nothing. */
    @Test
    fun eachRowJournalsItsPresetAndNothingToSaveEndsSkipped() = runBlocking {
        val items = f.seed(f.photo(1, 900_000), f.photo(2, 800_000))
        val runner = f.runner()
        runner.start(items, FakeEncoder(skip = setOf(items[1].key)), replaceOriginals = true)
        f.settle(runner)

        assertEquals(listOf("preset-1", "preset-2"), f.rows().map { it.preset })
        assertEquals(listOf(Completed, Skipped), f.rows().map { it.outcome })
        val skipped = f.rows()[1]
        assertTrue(!skipped.saveAttempted && skipped.replacementKey == null)
        assertEquals(listOf(Call.Trash(setOf(items[0].key))), f.mutations.calls)
    }

    /** COMP-08: a stop cancels the encode that runs, and a stop that comes as an encode ends saves nothing either. */
    @Test
    fun stopBeforeTheSwapSavesNothing() = runBlocking {
        val items = f.seed(f.photo(1, 900_000), f.photo(2, 800_000), f.photo(3, 700_000))
        val runner = f.runner()
        val started = CompletableDeferred<Unit>()
        val encoder = FakeEncoder(onEncode = {
            when (it.id) {
                // Item 1 ends normally, but the stop comes first: no copy.
                1L -> runner.stop()
                else -> Unit
            }
        })
        runner.start(items, encoder, replaceOriginals = true)
        f.settle(runner)
        assertEquals(listOf(Skipped), f.rows().map { it.outcome })
        assertEquals("Item 2 never starts", listOf(items[0].key), encoder.order)

        // An encode that never ends by itself: the stop cancels it.
        val second = f.runner()
        val hang = FakeEncoder(onEncode = { started.complete(Unit); kotlinx.coroutines.awaitCancellation() })
        second.start(listOf(items[1]), hang, replaceOriginals = true)
        withTimeout(5_000) { started.await() }
        assertEquals(items[1].key, second.progress.value.current)
        second.stop()
        f.settle(second)
        assertEquals(listOf(Skipped, Skipped), f.rows().map { it.outcome })
        assertTrue(f.rows().none { it.saveAttempted || it.replacementKey != null })
        assertEquals("No copy was inserted", items.map { it.key }.toSet(), f.store.files.keys)
        assertEquals(emptyList<Call>(), f.mutations.calls)
        assertEquals(null, second.progress.value.current)
    }

    /** A stop as an encode starts, before the runner holds that encode, still cancels it: the batch ends. */
    @Test
    fun aStopAsTheEncodeStartsStillCancelsIt() = runBlocking {
        val items = f.seed(f.photo(1))
        val runner = f.runner()
        runner.start(items, FakeEncoder(onEncode = { runner.stop(); kotlinx.coroutines.awaitCancellation() }), replaceOriginals = true)
        f.settle(runner)
        assertEquals(listOf(Skipped), f.rows().map { it.outcome })
        assertEquals(emptyList<Call>(), f.mutations.calls)
    }

    /** COMP-16: an original with a Completed or Kept row is done while its copy is in the library. */
    @Test
    fun alreadyCompressedNeedsALiveCopy() = runBlocking {
        val items = f.seed(f.photo(1), f.photo(2), f.photo(3, sizeBytes = 500))
        val runner = f.runner()
        runner.start(items.take(1), FakeEncoder(), replaceOriginals = true)
        f.settle(runner)
        runner.start(items.drop(1), FakeEncoder(), replaceOriginals = false)
        f.settle(runner)
        assertEquals(listOf(Completed, Kept, Skipped), f.rows().map { it.outcome })
        assertEquals(setOf(items[0].key, items[1].key), runner.alreadyCompressed())

        // The user deletes the copy of item 2: it is a candidate again.
        f.store.set(listOf(copyOf(items[1].key)), MediaColumns.IS_TRASHED, 1)
        assertEquals(setOf(items[0].key), runner.alreadyCompressed())
        assertEquals(runner.ownCopies() + runner.alreadyCompressed(), runner.excludedKeys())
    }

    @Test
    fun keepBothClosesTheKeptOriginalsUntilTheProcessEnds() = runBlocking {
        val items = f.seed(f.photo(1))
        val runner = f.runner()
        f.mutations.declined = true
        runner.start(items, FakeEncoder(), replaceOriginals = true)
        f.settle(runner)
        val kept = runner.keptOriginals()
        assertEquals(1, kept.size)

        runner.keepBoth(kept)
        assertEquals(emptyList<Any>(), runner.keptOriginals())
        assertEquals(Phase.Idle, runner.progress.value.phase)
        assertEquals("A new process lists them again", 1, f.runner().keptOriginals().size)
    }

    @Test
    fun theProgressCountsEachStep() {
        val progress = CompressionProgress(Phase.Copying, total = 3, replaceOriginals = true, outcomes = mapOf("a" to Pending, "b" to Skipped))
        assertEquals(2, progress.done)
        assertEquals(1, progress.count(Skipped))
        assertTrue(progress.running)
    }
}
