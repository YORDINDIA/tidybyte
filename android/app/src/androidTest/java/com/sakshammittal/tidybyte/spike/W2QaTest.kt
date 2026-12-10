package com.sakshammittal.tidybyte.spike

import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sakshammittal.tidybyte.app.TidyApplication
import com.sakshammittal.tidybyte.core.analysis.DefaultAnalysisEngine
import com.sakshammittal.tidybyte.core.analysis.image.ANALYSIS_EDGE
import com.sakshammittal.tidybyte.core.data.db.AssetFingerprint
import com.sakshammittal.tidybyte.core.media.api.DeckDecision
import com.sakshammittal.tidybyte.core.media.api.MediaItem
import com.sakshammittal.tidybyte.core.media.api.MediaQueries
import com.sakshammittal.tidybyte.core.media.thumbnail.LruThumbnailLoader
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Wave 2 QA probes (docs/SPIKES.md "Wave 2 QA"). Each logs to tag SPIKE; none asserts, the report reads the numbers. */
@RunWith(AndroidJUnit4::class)
class W2QaTest {
    private val container get() = (Spike.ctx.applicationContext as TidyApplication).container

    private suspend fun all() = container.media.query(MediaQueries.all)

    /** Item 1: what the Screen Recordings query finds. */
    @Test
    fun screenRecordings() = runBlocking {
        Spike.grantMediaRead()
        container.media.query(MediaQueries.screenRecordings).forEach { Spike.log("W2QA recording ${it.relativePath}${it.displayName}") }
    }

    /** Item 5: 2 Album decisions into the app's queue (no deck). `-e skip N` picks the bulk items after the first N. */
    @Test
    fun queueMoves() = runBlocking {
        Spike.grantMediaRead()
        val skip = androidx.test.platform.app.InstrumentationRegistry.getArguments().getString("skip", "0").toInt()
        val items = container.media.query(MediaQueries.album("Pictures/TBSeed/Bulk/")).sortedBy { it.displayName }.drop(skip).take(2)
        assumeTrue("bulk set missing", items.size == 2)
        items.forEach {
            container.db.deck().record(null, AssetFingerprint.of(it), DeckDecision.Album, "Pictures/TBSeed/W2Moves/", it.relativePath, "w2qa", System.currentTimeMillis())
            Spike.log("W2QA queued ${it.key} ${it.displayName}")
        }
    }

    /** Item 7: `reviewReasons.reason` on one item per expected reason, twice each (cold, then warm). */
    @Test
    fun reviewReasons() = runBlocking {
        Spike.grantMediaRead()
        val items = all()
        fun first(label: String, pick: (MediaItem) -> Boolean) = label to items.sortedBy { it.displayName }.first(pick)
        val cases = listOf(
            first("Blurry") { it.relativePath == "Pictures/TBSeed/Blurry/" },
            first("Dark") { it.relativePath == "Pictures/TBSeed/Dark/" },
            first("Bright") { it.relativePath == "Pictures/TBSeed/Overexposed/" },
            first("Screenshot") { MediaQueries.isScreenshot(it) },
            first("Large") { it.relativePath == "Movies/TBSeed/Large/" },
            first("null") { it.isFavorite },
        )
        repeat(2) { pass ->
            cases.forEach { (expected, item) ->
                val start = SystemClock.elapsedRealtimeNanos()
                val reason = container.reviewReasons.reason(item)
                val ms = (SystemClock.elapsedRealtimeNanos() - start) / 1e6
                Spike.log("W2QA reason pass=$pass ${item.relativePath}${item.displayName} expected=$expected got=$reason ms=${"%.1f".format(ms)}")
            }
        }
    }

    /** Item 6: `faces()` (ACCURATE, classification on) on 100 seeded photos at the analysis edge. Decode is not timed. */
    @Test
    fun facesTiming() = runBlocking {
        Spike.grantMediaRead()
        val photos = all().filter { !it.isVideo && it.relativePath.startsWith("Pictures/TBSeed/") && it.relativePath != "Pictures/TBSeed/Bulk/" }
            .sortedBy { it.relativePath + it.displayName }.take(100)
        assumeTrue("fewer than 100 seeded photos", photos.size == 100)
        val loader = LruThumbnailLoader(Spike.ctx)
        val engine = DefaultAnalysisEngine(Spike.ctx)
        val ms = photos.map { item ->
            val bitmap = checkNotNull(loader.decodeForAnalysis(item, ANALYSIS_EDGE)) { item.displayName }
            val start = SystemClock.elapsedRealtimeNanos()
            val faces = engine.faces(bitmap)
            ((SystemClock.elapsedRealtimeNanos() - start) / 1e6).also { if (faces.count > 0) Spike.log("W2QA faces ${item.displayName} $faces") }
        }
        engine.close()
        val warm = ms.drop(1).sorted()
        fun p(q: Double) = warm[((warm.size - 1) * q).toInt()]
        Spike.log("W2QA faces n=${ms.size} first=${"%.1f".format(ms[0])} p50=${"%.1f".format(p(0.5))} p95=${"%.1f".format(p(0.95))} max=${"%.1f".format(warm.last())} folders=${photos.groupingBy { it.relativePath }.eachCount()}")
    }
}
