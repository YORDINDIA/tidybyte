package com.sakshammittal.tidybyte.core.work.compression

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Process
import androidx.room.Room
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.WorkManager
import com.sakshammittal.tidybyte.app.MainActivity
import com.sakshammittal.tidybyte.core.data.db.CompressionMediaType
import com.sakshammittal.tidybyte.core.data.db.CompressionOutcome
import com.sakshammittal.tidybyte.core.data.db.TidyDatabase
import com.sakshammittal.tidybyte.core.data.guard.FingerprintAssetKeyGuard
import com.sakshammittal.tidybyte.core.data.journal.CompressionJournal
import com.sakshammittal.tidybyte.core.media.NoLibraryChanges
import com.sakshammittal.tidybyte.core.media.access.AndroidAccessRepository
import com.sakshammittal.tidybyte.core.media.api.MediaItem
import com.sakshammittal.tidybyte.core.media.api.MediaQuery
import com.sakshammittal.tidybyte.core.media.api.MediaSort
import com.sakshammittal.tidybyte.core.media.mutation.MediaStoreMutations
import com.sakshammittal.tidybyte.core.media.store.MediaStoreRepository
import com.sakshammittal.tidybyte.core.media.write.MediaWriter
import com.sakshammittal.tidybyte.spike.Answer
import com.sakshammittal.tidybyte.spike.Consent
import com.sakshammittal.tidybyte.spike.Spike
import com.sakshammittal.tidybyte.testing.markOnboarded
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * AND-33 on a device with the `seed.py favorites` set (5 JPEGs with dates, `IS_FAVORITE=1`): the real writer,
 * journal, trash engine and worker, with a test encoder that writes a half-size JPEG. Skips without the set.
 *
 * The crash check is two runs, because the kill ends the instrumentation too:
 * 1. `-e class ...CompressionDeviceTest#killAtCopy3` ends with "Process crashed": expected.
 * 2. `-e class ...CompressionDeviceTest#afterTheKillReconcileKeepsTwoAndFailsOne` checks the next launch.
 */
@RunWith(AndroidJUnit4::class)
class CompressionDeviceTest {
    private val db = Room.databaseBuilder(Spike.ctx, TidyDatabase::class.java, DB_NAME).build()
    private val media = MediaStoreRepository(Spike.ctx, db.moves(), NoLibraryChanges)
    private val access = AndroidAccessRepository(Spike.ctx)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Decodes at half size and writes JPEG quality 50: always smaller than the seeded originals. */
    private class HalfSizeJpeg(private val before: (Int) -> Unit = {}) : Encoder {
        private var n = 0
        override val mediaType = CompressionMediaType.Photo
        override fun preset(item: MediaItem) = "device-test"

        override suspend fun encode(original: MediaItem, out: File): EncodeResult {
            before(++n)
            val options = BitmapFactory.Options().apply { inSampleSize = 2 }
            val bitmap = checkNotNull(Spike.cr.openInputStream(original.uri)).use { BitmapFactory.decodeStream(it, null, options) }
            out.outputStream().use { checkNotNull(bitmap).compress(Bitmap.CompressFormat.JPEG, 50, it) }
            return EncodeResult("image/jpeg")
        }
    }

    @After
    fun tearDown() {
        scope.cancel()
        db.close()
    }

    /** The 3 largest photos of the favorites set, or a skip. */
    private suspend fun favorites(): List<MediaItem> {
        Spike.grantMediaRead()
        access.refresh()
        val items = media.query(MediaQuery(folders = setOf(FOLDER), sort = MediaSort.LargestFirst)).take(3)
        assumeTrue("Run scripts/fixtures/seed.py --sets favorites first", items.size == 3)
        return items
    }

    private fun runner(consent: Consent, calls: MutableList<String>) = CompressionRunner(
        Spike.ctx.cacheDir,
        CompressionJournal(db.compression(), db.fingerprints(), media, access),
        db.compression(),
        MediaWriter(Spike.ctx),
        media,
        FingerprintAssetKeyGuard(db.fingerprints(), media, access),
        engine(consent, calls),
        access,
        MutableStateFlow(true),
        { Long.MAX_VALUE },
        scope,
    ) { CompressionWorker.enqueue(WorkManager.getInstance(Spike.ctx)) }

    private fun engine(consent: Consent, calls: MutableList<String>) = MediaStoreMutations(
        Spike.ctx,
        access,
        { calls += "consent"; consent.run(it, "and33-${calls.size}", Answer.Allow).ok },
        db.moves(),
        FingerprintAssetKeyGuard(db.fingerprints(), media, access),
        media,
    )

    @Test
    fun threeCopiesInTheSameFolderThenOneTrashDialog() = runBlocking {
        Spike.ctx.deleteDatabase(DB_NAME)
        val originals = favorites()
        markOnboarded()
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            val consent = Consent(scenario)
            val calls = mutableListOf<String>()
            val runner = runner(consent, calls)
            assertEquals(CompressionRunner.Start.Started, runner.start(originals, HalfSizeJpeg(), replaceOriginals = true))
            withTimeout(300_000) { runner.progress.first { it.phase == CompressionProgress.Phase.Done } }
            val rows = db.compression().history().first()
            Spike.log("AND33 outcomes=${rows.map { it.outcome }} consents=${calls.size}")
            try {
                assertEquals("One trash dialog for the 3 originals", 1, calls.size)
                assertEquals(List(3) { CompressionOutcome.Completed }, rows.map { it.outcome })
                val copies = media.items(rows.map { it.replacementKey!! })
                for (original in originals) {
                    val copy = copies.getValue(rows.single { it.originalKey == original.key }.replacementKey!!)
                    Spike.log("AND33 ${original.displayName} -> ${copy.displayName} ${original.sizeBytes} -> ${copy.sizeBytes}")
                    assertEquals(FOLDER, copy.relativePath)
                    assertEquals(original.dateTakenMs, copy.dateTakenMs)
                    assertTrue(copy.isFavorite)
                    assertTrue(copy.sizeBytes < original.sizeBytes)
                }
                assertEquals("Originals are in the trash", emptyMap<String, MediaItem>(), media.items(originals.map { it.key }))
            } finally {
                // Put the fixture back: originals out of the trash, the copies into it.
                val engine = engine(consent, calls)
                // Trashing updates GENERATION_MODIFIED. Use current snapshots of these fixtures only.
                val keys = originals.map { it.key }.toSet()
                val inTrash = media.trashed().map { it.item }.filter { it.key in keys }
                val restored = engine.restore(inTrash)
                assertEquals(keys, restored.affected)
                engine.trash(media.items(rows.mapNotNull { it.replacementKey }).values)
            }
        }
    }

    @Test
    fun killAtCopy3(): Unit = runBlocking {
        Spike.ctx.deleteDatabase(DB_NAME)
        val originals = favorites()
        markOnboarded()
        val runner = runner(Consent(ActivityScenario.launch(MainActivity::class.java)), mutableListOf())
        // Copies 1 and 2 are saved and journaled; the process dies as copy 3 starts, as `am kill` would end it.
        runner.start(originals, HalfSizeJpeg { if (it == 3) Process.killProcess(Process.myPid()) }, replaceOriginals = true)
        withTimeout(300_000) { runner.progress.first { it.phase == CompressionProgress.Phase.Done } }
        error("The process should have died at copy 3")
    }

    @Test
    fun afterTheKillReconcileKeepsTwoAndFailsOne() = runBlocking {
        assumeTrue("Run killAtCopy3 first", File(Spike.ctx.getDatabasePath(DB_NAME).path).exists())
        val originals = favorites()
        markOnboarded()
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            val calls = mutableListOf<String>()
            val consent = Consent(scenario)
            runner(consent, calls).reconcile()
            val rows = db.compression().history().first().sortedBy { it.id }
            Spike.log("AND33 after kill: ${rows.map { it.outcome }}")
            try {
                assertEquals(listOf(CompressionOutcome.Kept, CompressionOutcome.Kept, CompressionOutcome.Failed), rows.map { it.outcome })
                assertEquals("Every original is present", originals.map { it.key }.toSet(), media.items(originals.map { it.key }).keys)
                assertEquals("Reconcile asks for nothing", 0, calls.size)
            } finally {
                engine(consent, calls).trash(media.items(rows.mapNotNull { it.replacementKey }).values)
                Spike.ctx.deleteDatabase(DB_NAME)
            }
        }
    }

    private companion object {
        const val DB_NAME = "and33-device-test.db"
        const val FOLDER = "Pictures/TBSeed/Favorites/"
    }
}
