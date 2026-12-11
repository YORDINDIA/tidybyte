package com.sakshammittal.tidybyte.feature.googlephotos

import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sakshammittal.tidybyte.core.media.api.BlurSensitivity
import com.sakshammittal.tidybyte.fakes.FakeAnalysisEngine
import com.sakshammittal.tidybyte.fakes.FakeGooglePhotosBackend
import com.sakshammittal.tidybyte.feature.googlephotos.api.CloudItem
import com.sakshammittal.tidybyte.feature.googlephotos.api.GooglePhotosError
import java.io.ByteArrayOutputStream
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.GraphicsMode

/** The scan rules of PRD §8 step 7, on fixture bitmaps served as PNG previews. Thresholds: SP8 (0.94 and 0.90). */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class GooglePhotosScanTest {
    private val analysis = FakeAnalysisEngine()
    private val backend = FakeGooglePhotosBackend()
    private val scanner = GooglePhotosScanner(backend, analysis)

    /** Embedding vectors by the pixel at (0, 0) of the preview. */
    private val vectors = mutableMapOf<Int, FloatArray>()
    private val colorById = mutableMapOf<String, Int>()

    private fun photo(id: String, w: Int = 64, h: Int = 64, name: String = "IMG_$id.jpg", mime: String = "image/jpeg") =
        CloudItem(id, false, null, name, mime, w, h, "https://lh3/$id")

    private fun video(id: String, name: String = "clip_$id.mp4") = CloudItem(id, true, null, name, "video/mp4", 1920, 1080, "https://lh3/$id")

    /** A preview bitmap with one colour per item, so the test can tell the items apart. */
    private fun previewOf(item: CloudItem): ByteArray {
        val color = colorById.getOrPut(item.id) { Color.rgb(10 + colorById.size * 30, 20, 200) }
        val bitmap = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }
        return ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
    }

    /** Puts each item's embedding in place: the item's colour maps to [vector]. */
    private fun embed(id: String, vector: FloatArray) {
        vectors[colorById.getOrPut(id) { Color.rgb(10 + colorById.size * 30, 20, 200) }] = vector
    }

    private fun setUp(items: List<CloudItem>, sizes: Map<String, Long?> = emptyMap()) {
        backend.preview = ::previewOf
        backend.size = { sizes[it.id] }
        analysis.embeddingOf = { bitmap -> vectors[bitmap.getPixel(0, 0)] }
        backend.items = items
    }

    private fun scan(items: List<CloudItem>, sizes: Map<String, Long?> = emptyMap(), largeFileBytes: Long = 10_000_000L): CloudScanResult {
        setUp(items, sizes)
        return runBlocking { scanner.scan(items, BlurSensitivity.Medium, largeFileBytes) { } }
    }

    @Test
    fun aNearIdenticalPairWithTheSameSizeIsAnExactDuplicateBestFirst() {
        val a = photo("a")
        val b = photo("b")
        embed("a", floatArrayOf(1f, 0f))
        embed("b", floatArrayOf(1f, 0f))
        val result = scan(listOf(a, b), sizes = mapOf("a" to 1_000_000L, "b" to 3_000_000L))
        val group = result.duplicateGroups.single()
        assertEquals(listOf("b", "a"), group.itemIds)
        assertTrue(result.similarGroups.isEmpty())
    }

    @Test
    fun aCosineBetweenTheSimilarAndTheDuplicateThresholdIsSimilar() {
        val a = photo("a")
        val b = photo("b")
        embed("a", floatArrayOf(1f, 0f))
        embed("b", floatArrayOf(0.92f, 0.3919f))
        val result = scan(listOf(a, b))
        assertEquals(1, result.similarGroups.size)
        assertTrue(result.duplicateGroups.isEmpty())
    }

    @Test
    fun aDuplicateNeedsIdenticalDimensions() {
        val a = photo("a", w = 64, h = 64)
        val b = photo("b", w = 128, h = 64)
        embed("a", floatArrayOf(1f, 0f))
        embed("b", floatArrayOf(1f, 0f))
        val result = scan(listOf(a, b))
        assertEquals(1, result.similarGroups.size)
        assertTrue(result.duplicateGroups.isEmpty())
    }

    @Test
    fun noEmbedderMeansNoGroups() {
        val result = scan(listOf(photo("a"), photo("b")))
        assertTrue(result.duplicateGroups.isEmpty() && result.similarGroups.isEmpty())
    }

    @Test
    fun screenshotsAreFoundByNameOrByAPngOfScreenAspect() {
        val items = listOf(
            photo("named", name = "Screenshot_2026.jpg"),
            photo("png", name = "IMG_png.png", mime = "image/png", w = 1000, h = 500),
            photo("tall", name = "IMG_tall.jpg", mime = "image/jpeg", w = 1000, h = 500),
            video("rec", name = "screen recording 1.mp4"),
            video("rpreplay", name = "RPReplay_Final1690000000.MP4"),
        )
        val result = scan(items)
        assertEquals(listOf("named", "png", "rec", "rpreplay"), result.screenshots)
    }

    @Test
    fun largeVideosAreAtOrAboveTheThresholdAndUnknownSizesAreNot() {
        val items = listOf(video("big"), video("small"), video("unknown"))
        val result = scan(items, sizes = mapOf("big" to 20_000_000L, "small" to 5_000_000L), largeFileBytes = 10_000_000L)
        assertEquals(listOf("big"), result.largeVideos)
    }

    @Test
    fun aFlatPhotoIsBlurry() {
        val result = scan(listOf(photo("flat")))
        assertEquals(listOf("flat"), result.blurry)
    }

    @Test
    fun recoverableCountsEachFlaggedItemOnceAndEveryGroupMemberButTheBest() {
        val a = photo("a", name = "Screenshot_a.jpg")
        val b = photo("b")
        val c = photo("c")
        embed("b", floatArrayOf(1f, 0f))
        embed("c", floatArrayOf(1f, 0f))
        val result = scan(
            listOf(a, b, c),
            sizes = mapOf("a" to 100L, "b" to 40L, "c" to 10L),
        )
        // Every flat fixture is blurry too, so a, b and c are flagged (100 + 40 + 10). c is also a group extra,
        // and it is counted once: the total is 150, not 160.
        assertEquals(150L, result.recoverableBytes())
    }

    @Test
    fun aFailedDownloadIsSkippedAndNotAnError() {
        val failing = photo("gone")
        val ok = photo("ok")
        setUp(listOf(failing, ok))
        backend.preview = { item -> if (item.id == "gone") throw GooglePhotosError.Http(500) else previewOf(item) }
        val result = runBlocking { scanner.scan(listOf(failing, ok), BlurSensitivity.Medium, 10_000_000L) { } }
        assertEquals(listOf("ok"), result.blurry)
    }

    @Test
    fun anExpiredTokenStopsTheScan() {
        setUp(listOf(photo("a")))
        backend.preview = { throw GooglePhotosError.Unauthorized }
        assertThrows(GooglePhotosError.Unauthorized::class.java) {
            runBlocking { scanner.scan(listOf(photo("a")), BlurSensitivity.Medium, 10_000_000L) { } }
        }
    }

    @Test
    fun progressEndsAtOne() {
        setUp(listOf(photo("a"), photo("b")))
        var last = 0f
        runBlocking { scanner.scan(listOf(photo("a"), photo("b")), BlurSensitivity.Medium, 10_000_000L) { last = it } }
        assertEquals(1f, last, 0.001f)
    }

    /** Videos only get a size step, so the total counts them once: a mixed pick still ends at 1. */
    @Test
    fun progressEndsAtOneWithVideos() {
        val items = listOf(photo("a"), video("v1"), video("v2"))
        setUp(items)
        var last = 0f
        runBlocking { scanner.scan(items, BlurSensitivity.Medium, 10_000_000L) { last = it } }
        assertEquals(1f, last, 0.001f)
    }

    /** Large libraries: progress at most once per percent, not once per item. */
    @Test
    fun progressIsReportedAtMostOncePerPercent() {
        val items = (1..300).map { video("v$it") }
        setUp(items)
        val reports = mutableListOf<Float>()
        runBlocking { scanner.scan(items, BlurSensitivity.Medium, 10_000_000L) { synchronized(reports) { reports += it } } }
        assertTrue("${reports.size} reports", reports.size <= 101)
        assertEquals(1f, reports.max(), 0.001f)
    }

    /** One preview download per photo: the embedding comes from the same bitmap as the hash. */
    @Test
    fun eachPreviewIsDownloadedOnce() {
        val a = photo("a")
        val b = photo("b")
        embed("a", floatArrayOf(1f, 0f))
        embed("b", floatArrayOf(1f, 0f))
        setUp(listOf(a, b))
        val downloads = AtomicInteger(0)
        backend.preview = { downloads.incrementAndGet(); previewOf(it) }
        val result = runBlocking { scanner.scan(listOf(a, b), BlurSensitivity.Medium, 10_000_000L) { } }
        assertEquals(1, result.duplicateGroups.size)
        assertEquals(2, downloads.get())
    }

    /**
     * Many uniform photos share one aHash, so every pair is an aHash candidate. 3,000 of them make 4,498,500 pairs: the
     * scan must group them without keeping every pair (or an edge per pair) in memory at once.
     */
    @Test
    fun manyMatchingHashesGroupWithoutRetainingEveryPair() {
        val items = (0 until 3_000).map { photo("p%04d".format(it)) }
        val preview = previewOf(items.first())
        setUp(items)
        backend.preview = { preview }
        analysis.embeddingOf = { floatArrayOf(1f, 0f) }
        val result = runBlocking { scanner.scan(items, BlurSensitivity.Medium, 10_000_000L) { } }
        assertEquals(items.map { it.id }.toSet(), result.duplicateGroups.single().itemIds.toSet())
        assertTrue(result.similarGroups.isEmpty())
    }

    /** The duplicate test still needs every pair inside the aHash bound, not only a chain of near pairs. */
    @Test
    fun aGroupWithAPairOutsideTheAHashBoundIsSimilarNotDuplicate() {
        val items = listOf(photo("a"), photo("b"), photo("c"))
        // a and c differ in 16 aHash bits; b sits 8 bits from each, so only a-b and b-c are candidates.
        val grids = mapOf(
            "a" to Long.MIN_VALUE,
            "b" to (Long.MIN_VALUE or 0xFFL),
            "c" to (Long.MIN_VALUE or 0xFFFFL),
        )
        setUp(items)
        backend.preview = { item -> hashPreview(grids.getValue(item.id)) }
        analysis.embeddingOf = { floatArrayOf(1f, 0f) }
        val result = runBlocking { scanner.scan(items, BlurSensitivity.Medium, 10_000_000L) { } }
        assertTrue(result.duplicateGroups.isEmpty())
        assertEquals(setOf("a", "b", "c"), result.similarGroups.single().itemIds.toSet())
    }

    /** An 8 x 8 PNG whose aHash is [bits] (at least one bit set): set bits are white, clear bits black. */
    private fun hashPreview(bits: Long): ByteArray {
        val bitmap = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
        for (i in 0 until 64) bitmap.setPixel(i % 8, i / 8, if ((bits ushr i) and 1L == 1L) Color.WHITE else Color.BLACK)
        return ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
    }

    /**
     * The grouping (up to one cosine per candidate pair) also runs on the cpu dispatcher. Every download fails here, so
     * no decode dispatches: the one dispatch left is the grouping's.
     */
    @Test
    fun theGroupingRunsOnTheCpuDispatcher() {
        val executor = Executors.newSingleThreadExecutor { Thread(it, "scan-cpu") }
        try {
            val dispatches = AtomicInteger(0)
            val cpu = object : CoroutineDispatcher() {
                override fun dispatch(context: CoroutineContext, block: Runnable) {
                    dispatches.incrementAndGet()
                    executor.execute(block)
                }
            }
            val items = listOf(photo("a"), photo("b"))
            setUp(items)
            backend.preview = { throw GooglePhotosError.Http(500) }
            val result = runBlocking { GooglePhotosScanner(backend, analysis, cpu).scan(items, BlurSensitivity.Medium, 10_000_000L) { } }
            assertTrue(result.duplicateGroups.isEmpty() && result.similarGroups.isEmpty())
            assertTrue("dispatches: ${dispatches.get()}", dispatches.get() >= 1)
        } finally {
            executor.shutdown()
        }
    }

    /** The decode and the image math leave the caller's thread (the main thread in the app). */
    @Test
    fun theImageMathRunsOnTheCpuDispatcher() {
        val executor = Executors.newSingleThreadExecutor { Thread(it, "scan-cpu") }
        try {
            val threads = mutableSetOf<String>()
            val cpuScanner = GooglePhotosScanner(backend, analysis, executor.asCoroutineDispatcher())
            setUp(listOf(photo("a")))
            analysis.embeddingOf = { synchronized(threads) { threads += Thread.currentThread().name }; null }
            runBlocking { cpuScanner.scan(listOf(photo("a")), BlurSensitivity.Medium, 10_000_000L) { } }
            // Coroutine debug mode appends " @coroutine#n" to the thread name.
            assertTrue(threads.toString(), threads.isNotEmpty() && threads.all { it.startsWith("scan-cpu") })
        } finally {
            executor.shutdown()
        }
    }
}
