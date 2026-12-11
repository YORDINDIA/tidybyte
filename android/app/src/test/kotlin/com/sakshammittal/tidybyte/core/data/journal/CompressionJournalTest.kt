package com.sakshammittal.tidybyte.core.data.journal

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sakshammittal.tidybyte.core.data.db.CompressionMediaType
import com.sakshammittal.tidybyte.core.data.db.CompressionOutcome
import com.sakshammittal.tidybyte.core.data.db.CompressionOutcome.Completed
import com.sakshammittal.tidybyte.core.data.db.CompressionOutcome.Failed
import com.sakshammittal.tidybyte.core.data.db.CompressionOutcome.Kept
import com.sakshammittal.tidybyte.core.data.db.CompressionOutcome.Pending
import com.sakshammittal.tidybyte.core.data.db.CompressionRecord
import com.sakshammittal.tidybyte.core.data.db.TidyDatabase
import com.sakshammittal.tidybyte.core.data.guard.FingerprintAssetKeyGuard
import com.sakshammittal.tidybyte.core.media.api.MediaAccess
import com.sakshammittal.tidybyte.core.media.api.MediaItem
import com.sakshammittal.tidybyte.core.media.api.MediaRepository
import com.sakshammittal.tidybyte.fakes.FakeAccessRepository
import com.sakshammittal.tidybyte.fakes.FakeMediaRepository
import com.sakshammittal.tidybyte.fakes.mediaItem
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CompressionJournalTest {
    private lateinit var db: TidyDatabase
    private val original = mediaItem(1, sizeBytes = 10_000)
    private val copy = mediaItem(2, sizeBytes = 4_000)
    private val media = FakeMediaRepository(listOf(original))
    private val access = FakeAccessRepository()
    private lateinit var journal: CompressionJournal

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), TidyDatabase::class.java).build()
        journal = CompressionJournal(db.compression(), db.fingerprints(), media, access) { 42 }
    }

    @After
    fun tearDown() = db.close()

    private suspend fun row(id: Long): CompressionRecord = db.compression().get(id)!!

    private suspend fun begin() = journal.beginPending(original, CompressionMediaType.Photo, "high", deletesOriginal = true)

    /** Runs the swap up to [step] (1 to 5), then "crashes": the next launch only reconciles. */
    private suspend fun crashAfter(step: Int): Long {
        val id = begin()
        if (step >= 2) journal.markSaveAttempted(id)
        if (step >= 3) {
            media.library += copy
            journal.recordReplacement(id, copy)
        }
        // Step 4, trash requested: the dialog was up, nothing changed. Step 5, trash confirmed: the original is trashed.
        if (step >= 5) media.library -= original
        journal.reconcile()
        return id
    }

    @Test
    fun theNormalPathKeepsEverySize() = runTest {
        val id = begin()
        assertEquals(
            CompressionRecord(id, original.key, null, CompressionMediaType.Photo, 10_000, 0, "high", Pending, false, true, 42),
            row(id),
        )
        journal.markSaveAttempted(id)
        journal.recordReplacement(id, copy)
        journal.finalize(id, Completed)
        assertEquals(
            CompressionRecord(id, original.key, copy.key, CompressionMediaType.Photo, 10_000, 4_000, "high", Completed, true, true, 42),
            row(id),
        )
        assertEquals(6_000L, row(id).savedBytes)
    }

    /** SAFE-11: the Android table. No row ever resolves to a trash or a delete. */
    @Test
    fun resolutionTable() {
        assertEquals(Completed, CompressionJournal.resolve(originalPresent = false, replacementPresent = true))
        assertEquals(Kept, CompressionJournal.resolve(originalPresent = true, replacementPresent = true))
        assertEquals(Failed, CompressionJournal.resolve(originalPresent = true, replacementPresent = false))
        assertEquals(Failed, CompressionJournal.resolve(originalPresent = false, replacementPresent = false))
    }

    /** SAFE-11: a crash after each step settles to the right outcome, and the original is never touched. */
    @Test
    fun crashAfterEachStepNeverLosesTheOriginal() = runTest {
        val expected = mapOf(1 to Failed, 2 to Failed, 3 to Kept, 4 to Kept, 5 to Completed)
        for ((step, outcome) in expected) {
            media.library = listOf(original)
            val id = crashAfter(step)
            assertEquals("crash after step $step", outcome, row(id).outcome)
            if (step < 5) assertEquals("crash after step $step", true, original in media.library)
        }
        // Only the finished swap counts as savings, with the size journaled when the copy was saved.
        assertEquals(listOf(6_000L), db.compression().completed().first().map { it.savedBytes })
    }

    /** SAFE-11: the copy the journal names is gone (the user deleted it), so the original is the only version. */
    @Test
    fun aJournaledCopyThatIsGoneFails() = runTest {
        val id = begin()
        journal.markSaveAttempted(id)
        journal.recordReplacement(id, copy)
        journal.reconcile()
        assertEquals(Failed, row(id).outcome)
        assertEquals(listOf(original), media.library)
    }

    @Test
    fun replacedCopyIdCannotTurnACrashIntoACompletedSwap() = runTest {
        val id = begin()
        journal.markSaveAttempted(id)
        journal.recordReplacement(id, copy)
        media.library = listOf(copy.copy(displayName = "another-photo.jpg"))
        journal.reconcile()
        assertEquals(Failed, row(id).outcome)
        assertEquals(0L, row(id).savedBytes)
    }

    /** PRD §1.1: both keys of a row follow their files through a MediaStore rebuild, or read as gone. */
    @Test
    fun aVersionChangeReKeysJournalRows() = runTest {
        val kept = begin()
        journal.markSaveAttempted(kept)
        journal.recordReplacement(kept, copy)
        val lost = journal.beginPending(mediaItem(3), CompressionMediaType.Video, "720p", deletesOriginal = true)
        journal.markSaveAttempted(lost)
        journal.recordReplacement(lost, mediaItem(4))
        // The rebuild gives both versions of the first swap new `_ID`s; the second swap's copy is gone.
        media.library = listOf(original.copy(id = 11), copy.copy(id = 12), mediaItem(3).copy(id = 13))

        FingerprintAssetKeyGuard(db.fingerprints(), media, access).onVersionChanged()
        journal.reconcile()

        fun CompressionRecord.state() = Triple(originalKey, replacementKey, outcome)
        assertEquals(Triple("external_primary:11", "external_primary:12", Kept), row(kept).state())
        assertEquals(Triple("external_primary:13", "dropped:external_primary:4", Failed), row(lost).state())
    }

    @Test
    fun detachedVolumeDefersOnlyDependentRowsUntilItRemounts() = runTest {
        val sd = "1234-abcd"
        val sdOriginal = original.copy(id = 3, volume = sd)
        val sdCopy = copy.copy(id = 4, volume = sd)
        // A replacement can live on a different volume from its original.
        val crossOriginal = original.copy(id = 5, volume = sd)
        val crossCopy = copy.copy(id = 6)
        var mounted = false
        val storage = object : MediaRepository by media {
            override suspend fun itemsForReconciliation(keys: Collection<String>) =
                if (!mounted && keys.any { it.startsWith("$sd:") }) null else media.items(keys)
        }
        journal = CompressionJournal(db.compression(), db.fingerprints(), storage, access) { 42 }

        suspend fun crash(original: MediaItem, copy: MediaItem): Long {
            val id = journal.beginPending(original, CompressionMediaType.Photo, "high", deletesOriginal = true)
            journal.markSaveAttempted(id)
            journal.recordReplacement(id, copy)
            return id
        }
        val onSd = crash(sdOriginal, sdCopy)
        val acrossVolumes = crash(crossOriginal, crossCopy)
        val onPrimary = crash(original, copy)
        media.library = listOf(original, copy, crossCopy)

        journal.reconcile()
        assertEquals(Pending, row(onSd).outcome)
        assertEquals(Pending, row(acrossVolumes).outcome)
        assertEquals(Kept, row(onPrimary).outcome)

        mounted = true
        media.library += listOf(sdOriginal, sdCopy, crossOriginal)
        journal.reconcile()
        assertEquals(Kept, row(onSd).outcome)
        assertEquals(Kept, row(acrossVolumes).outcome)
        assertEquals(Kept, row(onPrimary).outcome)
    }

    @Test
    fun incompleteReadWithoutAnSdCardCannotSettleRows() = runTest {
        val id = begin()
        journal.recordReplacement(id, copy)
        media.library = emptyList()
        media.reconciliationUnavailable = true
        journal.reconcile()
        assertEquals(Pending, row(id).outcome)

        media.reconciliationUnavailable = false
        journal.reconcile()
        assertEquals(Failed, row(id).outcome)
    }

    @Test
    fun reconcileLeavesSettledRowsAlone() = runTest {
        val id = begin()
        journal.finalize(id, CompressionOutcome.Skipped)
        media.library = listOf(mediaItem(9))
        journal.reconcile()
        assertEquals(CompressionOutcome.Skipped, row(id).outcome)
    }

    /** SAFE-11 and SAFE-17: under partial or no access a missing item may be hidden, so nothing is settled. */
    @Test
    fun partialAccessSkipsReconcile() = runTest {
        val id = begin()
        media.library = emptyList()
        for (state in listOf(MediaAccess.Partial, MediaAccess.None)) {
            access.current.value = access.current.value.copy(media = state)
            journal.reconcile()
            assertEquals(Pending, row(id).outcome)
        }
    }
}
