package com.sakshammittal.tidybyte.feature.cleanup

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.Room
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sakshammittal.tidybyte.app.MainActivity
import com.sakshammittal.tidybyte.core.analysis.DefaultAnalysisEngine
import com.sakshammittal.tidybyte.core.data.api.CleanupKind
import com.sakshammittal.tidybyte.core.data.api.ScanRun
import com.sakshammittal.tidybyte.core.data.db.TidyDatabase
import com.sakshammittal.tidybyte.core.data.guard.FingerprintAssetKeyGuard
import com.sakshammittal.tidybyte.core.data.ledger.RoomCleanupLedger
import com.sakshammittal.tidybyte.core.data.prefs.Preferences
import com.sakshammittal.tidybyte.core.media.NoLibraryChanges
import com.sakshammittal.tidybyte.core.media.access.AndroidAccessRepository
import com.sakshammittal.tidybyte.core.media.api.CleanupTool
import com.sakshammittal.tidybyte.core.media.api.MediaAccess
import com.sakshammittal.tidybyte.core.media.api.MediaItem
import com.sakshammittal.tidybyte.core.media.api.MediaQueries
import com.sakshammittal.tidybyte.core.media.api.MediaQuery
import com.sakshammittal.tidybyte.core.media.delete.CleanupDeleteFlow
import com.sakshammittal.tidybyte.core.media.delete.kind
import com.sakshammittal.tidybyte.core.media.mutation.MediaStoreMutations
import com.sakshammittal.tidybyte.core.media.store.MediaStoreRepository
import com.sakshammittal.tidybyte.core.media.thumbnail.LruThumbnailLoader
import com.sakshammittal.tidybyte.feature.cleanup.bursts.BurstScanner
import com.sakshammittal.tidybyte.feature.cleanup.common.SavedGroup
import com.sakshammittal.tidybyte.feature.cleanup.common.extras
import com.sakshammittal.tidybyte.feature.cleanup.duplicates.DuplicateScanType
import com.sakshammittal.tidybyte.feature.cleanup.duplicates.DuplicateScanner
import com.sakshammittal.tidybyte.spike.Answer
import com.sakshammittal.tidybyte.spike.Consent
import com.sakshammittal.tidybyte.spike.Spike
import com.sakshammittal.tidybyte.testing.markOnboarded
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * AND-23 and AND-27 on a device with the `seed.py` sets: the real MediaStore repository, `DefaultAnalysisEngine`
 * and thumbnail loader find the exact copies, the near-duplicate variants and the Pixel, Samsung and rapid-shot
 * bursts. A delete of one burst's suggestion credits the ledger, then Restore puts the frames back. Skips on a
 * device without the fixtures. Logcat tag SPIKE prints each group.
 */
@RunWith(AndroidJUnit4::class)
class GroupToolsDeviceTest {
    private val db = Room.inMemoryDatabaseBuilder(Spike.ctx, TidyDatabase::class.java).build()
    private val media = MediaStoreRepository(Spike.ctx, db.moves(), NoLibraryChanges)
    private val thumbnails = LruThumbnailLoader(Spike.ctx)

    /** A run with no checkpoint, as on a first scan. */
    private class FirstRun<C> : ScanRun<C> {
        override val resumeFrom: C? = null

        override suspend fun progress(fraction: Float) = Unit

        override suspend fun checkpoint(state: C) = Unit

        override fun recordCount(count: Int) = Unit
    }

    private fun SavedGroup.names() = items.map { it.displayName }.toSet()

    @After
    fun tearDown() = db.close()

    @Test
    fun duplicatesFindTheExactCopiesAndTheNearVariants() = runBlocking {
        Spike.grantMediaRead()
        val prefixes = setOf("Pictures/TBSeed/Duplicates/", "Pictures/TBSeed/NearDuplicates/", "Pictures/TBSeed/Distinct/")
        val items = media.query(MediaQuery(pathPrefixes = prefixes))
        assumeTrue("seed.py exact, near and distinct sets missing", items.map { it.relativePath }.toSet().size == 3)
        val engine = DefaultAnalysisEngine(Spike.ctx)
        val result = try {
            DuplicateScanner.of(engine, thumbnails).scan(FirstRun(), DuplicateScanType.All, items)
        } finally {
            engine.close()
        }
        result.exact.forEach { Spike.log("W3C exact ${it.names()}") }
        result.visual.forEach { Spike.log("W3C visual ${it.names()}") }
        Spike.log("W3C duplicates skipped=${result.skipped}")

        // dup_<g>_<copy>.jpg: 5 groups of 2 or 3 byte-identical copies, and nothing else is byte-identical.
        val copies = (0 until 5).map { g -> "abc".take(2 + g % 2).map { c -> "dup_%02d_%c.jpg".format(g, c) }.toSet() }.toSet()
        assertEquals(copies, result.exact.map { it.names() }.toSet())
        // near_<b>_<variant>.jpg: each base groups at least 3 of its 5 variants, and no group mixes two pictures.
        fun base(name: String) = if (name.startsWith("near_")) name.split('_').take(2).joinToString("_") else name
        result.visual.forEach { group -> assertEquals("mixed group ${group.names()}", 1, group.names().map(::base).toSet().size) }
        for (b in 0 until 12) {
            val base = "near_%02d".format(b)
            val largest = result.visual.filter { base(it.names().first()) == base }.maxOfOrNull { it.items.size } ?: 0
            assertTrue("$base groups $largest of 5 variants", largest >= 3)
        }
        assertEquals(0, result.skipped)
    }

    @Test
    fun burstsGroupPixelSamsungAndRapidShotsButNotTheControl() = runBlocking {
        Spike.grantMediaRead()
        val result = BurstScanner.of(thumbnails).scan(FirstRun(), burstFrames())
        result.groups.forEach { Spike.log("W3C burst ${it.id} keeper=${it.keeperKey} ${it.names()}") }

        val groups = result.groups.map { it.names() }
        val samsung = groups.single { names -> names.all { it.matches(Regex("""\d{8}_\d{6}_\d{3}\.jpg""")) } }
        val pixelBurst = groups.single { names -> names.all { "_BURST" in it } }
        val pixelRaw = groups.single { names -> names.all { it.startsWith("PXL_") } }
        val rapid = groups.single { names -> names.all { it.startsWith("IMG_") } }
        assertEquals(listOf(6, 5, 5, 4), listOf(samsung, pixelBurst, pixelRaw, rapid).map { it.size })
        assertEquals((1001..1004).map { "IMG_$it.jpg" }.toSet(), rapid)
        // IMG_2001..2003 are 10 s apart: no group. Most frames first.
        assertEquals(4, groups.size)
        assertEquals(result.groups.map { it.items.size }.sortedDescending(), result.groups.map { it.items.size })
        // The camera's cover keeps the Pixel burst.
        val burst = result.groups.single { it.names() == pixelBurst }
        val cover = burst.items.single { it.displayName.endsWith("_COVER.jpg") }
        assertEquals(cover.key, burst.keeperKey)
        assertTrue(cover.key in result.covers)
    }

    @Test
    fun deletingOneBurstSuggestionCreditsTheLedgerThenRestores() = runBlocking {
        Spike.grantMediaRead()
        val access = AndroidAccessRepository(Spike.ctx)
        assumeTrue("needs full read access", access.state.value.media == MediaAccess.Full)
        val rapid = BurstScanner.of(thumbnails).scan(FirstRun(), burstFrames()).groups
            .map { it.group() }
            .single { group -> group.items.all { it.displayName.startsWith("IMG_10") } }
        val suggestion = rapid.extras()
        assertEquals(3, suggestion.size)
        val scope = CoroutineScope(Dispatchers.IO + Job())
        val prefs = Preferences(
            PreferenceDataStoreFactory.create(scope = scope, produceFile = { File(Spike.ctx.cacheDir, "w3c-${System.nanoTime()}.preferences_pb") }),
        )
        val ledger = RoomCleanupLedger(db.ledger(), db.compression(), prefs)
        markOnboarded()
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            val consent = Consent(scenario)
            var step = 0
            val engine = MediaStoreMutations(
                Spike.ctx,
                access,
                { consent.run(it, "w3c-burst-${step++}", Answer.Allow).ok },
                db.moves(),
                FingerprintAssetKeyGuard(db.fingerprints(), media, access),
                media,
            )
            val flow = CleanupDeleteFlow(media, access, engine, ledger)
            val outcome = flow.delete(CleanupTool.Bursts.kind, suggestion)
            try {
                Spike.log("W3C delete credited=${outcome.credited.size} failed=${outcome.failed.size} declined=${outcome.declined}")
                assertEquals(suggestion.map { it.key }.toSet(), outcome.credited.map { it.key }.toSet())
                val row = db.ledger().all().first().single()
                assertEquals(CleanupKind.Bursts, row.kind)
                assertEquals(3, row.itemCount)
                assertEquals(suggestion.sumOf { it.sizeBytes }, row.freedBytes)
            } finally {
                outcome.notice?.let { notice ->
                    val restored = flow.restore(notice)
                    Spike.log("W3C restore affected=${restored.affected.size} declined=${restored.declined}")
                    assertEquals(outcome.credited.map { it.key }.toSet(), restored.affected)
                }
                scope.cancel()
            }
        }
    }

    /** Only the burst sets. A converted Motion Photo can have multiple still copies from another test. */
    private suspend fun burstFrames(): List<MediaItem> {
        val folders = setOf("DCIM/TBSeed/BurstsPixel/", "DCIM/TBSeed/BurstsSamsung/", "DCIM/TBSeed/Rapid/")
        val frames = media.query(MediaQueries.photos.copy(folders = folders))
        assumeTrue("seed.py burst sets missing", frames.map { it.relativePath }.toSet() == folders)
        return frames
    }
}
