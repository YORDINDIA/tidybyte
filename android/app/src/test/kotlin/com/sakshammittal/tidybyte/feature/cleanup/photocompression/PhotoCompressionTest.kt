package com.sakshammittal.tidybyte.feature.cleanup.photocompression

import android.graphics.Bitmap
import android.media.MediaFormat
import androidx.exifinterface.media.ExifInterface
import androidx.lifecycle.SavedStateHandle
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sakshammittal.tidybyte.core.analysis.motion.MotionPhotoFixtures
import com.sakshammittal.tidybyte.core.analysis.motion.MotionPhotoFixtures.ArraySource
import com.sakshammittal.tidybyte.core.data.db.CompressionOutcome
import com.sakshammittal.tidybyte.core.data.prefs.PrefKeys
import com.sakshammittal.tidybyte.core.data.prefs.Preferences
import com.sakshammittal.tidybyte.core.media.api.MediaItem
import com.sakshammittal.tidybyte.core.media.delete.CleanupDeleteFlow
import com.sakshammittal.tidybyte.core.work.compression.CompressionFixture
import com.sakshammittal.tidybyte.core.work.compression.CompressionProgress.Phase
import com.sakshammittal.tidybyte.core.work.compression.CompressionRunner
import com.sakshammittal.tidybyte.core.work.compression.jpegBytes
import com.sakshammittal.tidybyte.fakes.FakeCleanupLedger
import com.sakshammittal.tidybyte.fakes.mediaItem
import com.sakshammittal.tidybyte.fakes.testPreferences
import com.sakshammittal.tidybyte.feature.cleanup.common.CompressionMessage
import com.sakshammittal.tidybyte.feature.cleanup.common.CompressionRow
import com.sakshammittal.tidybyte.feature.cleanup.common.KeepReason
import com.sakshammittal.tidybyte.feature.cleanup.common.afterProcessDeath
import com.sakshammittal.tidybyte.feature.cleanup.common.idleMain
import java.io.ByteArrayOutputStream
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.annotation.GraphicsMode

/** AND-36 (PRD §3.3, D6): the candidates, the presets, the max-size search, the format, and the ViewModel on the engine. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PhotoCompressionTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val f = CompressionFixture()
    private val prefsScope = CoroutineScope(Dispatchers.IO + Job())
    private val preferences: Preferences by lazy { testPreferences(tmp.root, prefsScope) }
    private val appScope = CoroutineScope(Dispatchers.Unconfined + Job())

    @After
    fun tearDown() {
        f.close()
        prefsScope.cancel()
        appScope.cancel()
    }

    /** Writes a small JPEG, except: [cannotFit] limits return null, and [onCompress] runs first. */
    private class FakeCompressor(var cannotFit: Set<Long> = emptySet(), var onCompress: suspend (MediaItem) -> Unit = {}) : PhotoCompressor {
        val calls = mutableListOf<Pair<String, String>>()

        override suspend fun compress(original: MediaItem, preset: PhotoPreset, out: File): String? {
            calls += original.key to preset.id
            onCompress(original)
            if (preset.targetBytes in cannotFit) return null
            out.writeBytes(jpegBytes(40))
            return "image/jpeg"
        }
    }

    private val compressor = FakeCompressor()

    private fun model(
        runner: CompressionRunner,
        handle: SavedStateHandle = SavedStateHandle(),
        photoCompressor: PhotoCompressor = compressor,
    ) = PhotoCompressionViewModel(
        handle, f.repo, CleanupDeleteFlow(f.repo, f.access, f.mutations, FakeCleanupLedger()), appScope, runner, preferences,
        photoCompressor, tmp.newFolder(),
    ).also { vm -> until { vm.visible.value != null && vm.presets.value.default == PhotoPreset.High } }

    /** The DataStore and the journal answer on IO; the ViewModel takes them on the main looper. */
    private fun until(check: () -> Boolean) {
        val end = System.currentTimeMillis() + 5_000
        while (!check()) {
            check(System.currentTimeMillis() < end) { "Timed out" }
            idleMain()
            Thread.sleep(5)
        }
    }

    private fun keys(vm: PhotoCompressionViewModel): List<String> {
        idleMain()
        return vm.visible.value.orEmpty().map { it.key }
    }

    private fun photo(id: Long, mb: Double, name: String = "IMG_$id.jpg", mimeType: String = "image/jpeg") =
        mediaItem(id, name, mimeType = mimeType, sizeBytes = (mb * 1_000_000).toLong(), dateTakenMs = 1_600_000_000_000 + id)

    @Test
    fun candidatesLeaveOutVideosAndMotionPhotos() {
        val plain = photo(1, 3.0)
        val video = mediaItem(2, "VID_2.mp4", mimeType = "video/mp4", sizeBytes = 9_000_000)
        val motion = photo(3, 4.0, "PXL_20260101.MP.jpg")
        assertEquals(listOf(plain), PhotoCompressionPolicy.listed(listOf(plain, video, motion)))
    }

    /** The XMP marks a Motion Photo whatever the name, also when the video cannot be located. */
    @Test
    fun embeddedMotionIsFoundFromTheXmpAlone() {
        val video = MotionPhotoFixtures.video(64)
        val pixel = MotionPhotoFixtures.pixelFile(video)
        val container = MotionPhotoFixtures.jpeg(MotionPhotoFixtures.seedXmp(video.size.toLong())) + video
        val flaggedNoVideo = MotionPhotoFixtures.jpeg(MotionPhotoFixtures.xmp(attrs = """GCamera:MotionPhoto="1""""))
        val otherXmp = MotionPhotoFixtures.jpeg(MotionPhotoFixtures.xmp(attrs = """GCamera:MotionPhoto="0""""))
        listOf(pixel, container, flaggedNoVideo).forEach { assertTrue(PhotoCompressionPolicy.embedsMotion(ArraySource(it))) }
        listOf(otherXmp, MotionPhotoFixtures.jpeg(null), jpegBytes(40)).forEach { assertFalse(PhotoCompressionPolicy.embedsMotion(ArraySource(it))) }
    }

    /**
     * A Motion Photo renamed to `holiday.jpg` passes the name rule and is listed. With Replace Originals on, the real
     * codec reads its XMP and fails the item before any decode: no copy is saved and the original is never trashed.
     */
    @Test
    fun aRenamedMotionPhotoFailsAndKeepsItsOriginal() {
        val motion = photo(1, 3.0, "holiday.jpg")
        assertEquals(listOf(motion), PhotoCompressionPolicy.listed(listOf(motion)))
        val items = runBlocking { f.seed(motion) }
        f.store.files.getValue(items[0].key).writeBytes(decodableMotionPhoto(MotionPhotoFixtures.video(4_096)))
        val runner = f.runner()
        val vm = model(runner, photoCompressor = PhotoCodec(f.app, PhotoFormat.Jpeg))
        assertEquals(listOf(items[0].key), keys(vm))
        assertTrue(vm.deleteOriginals.value)

        vm.compress(items)
        runBlocking { f.settle(runner) }
        until { vm.session.progress.value?.phase == Phase.Done && vm.rows.value[items[0].key] != null }
        assertEquals(0, f.trashed(items[0].key))
        assertEquals(CompressionRow.Failed, vm.rows.value[items[0].key])
        assertEquals(listOf(CompressionOutcome.Failed), runBlocking { f.rows() }.map { it.outcome })
        assertTrue(runBlocking { f.rows() }.none { it.saveAttempted || it.replacementKey != null })
        assertEquals(setOf(items[0].key), f.store.files.keys)
        assertEquals(emptyList<Any>(), f.mutations.calls)
    }

    /**
     * A video the XMP does not mark is still found: a Samsung `MotionPhoto_Data` trailer, a HEIC with an `mpvd` box or an
     * appended MP4. A HEIF's own `ftyp` at offset 4, a plain JPEG and a stray `ftyp` with no box size are not videos.
     */
    @Test
    fun anEmbeddedVideoIsFoundWithoutXmp() {
        val video = MotionPhotoFixtures.video(4_096)
        val heic = box("ftyp", "heicmif1heic".toByteArray(Charsets.US_ASCII)) + box("meta", ByteArray(64)) + box("mdat", ByteArray(512) { 7 })
        val found = listOf(samsungMotionPhoto(jpegBytes(40), video), heic + box("mpvd", video), heic + video)
        found.forEach { assertTrue(PhotoCompressionPolicy.embedsMotion(ArraySource(it))) }
        val stray = jpegBytes(40) + "AAAAftypisom".toByteArray(Charsets.US_ASCII)
        listOf(heic, jpegBytes(200), stray, MotionPhotoFixtures.jpeg(null)).forEach {
            assertFalse(PhotoCompressionPolicy.embedsMotion(ArraySource(it)))
        }
    }

    /** The scan reads in chunks: a box size and `ftyp` split across a chunk boundary is still found. */
    @Test
    fun anEmbeddedVideoAcrossAChunkBoundaryIsFound() {
        val chunk = 256 * 1024
        for (start in chunk - 9..chunk + 1) {
            val bytes = ByteArray(start) { 3 } + MotionPhotoFixtures.video(64)
            assertTrue("video at $start", PhotoCompressionPolicy.embedsVideo(ArraySource(bytes)))
        }
        assertFalse(PhotoCompressionPolicy.embedsVideo(ArraySource(ByteArray(chunk * 2 + 5) { 3 })))
    }

    /**
     * A Samsung Motion Photo keeps its default name (`20240101_120000.jpg`, no `.MP.` or `MVIMG_`) and has no Motion Photo
     * XMP: the real codec finds the video in its trailer and fails the item, so the original is never trashed.
     */
    @Test
    fun aSamsungMotionPhotoFailsAndKeepsItsOriginal() {
        val motion = photo(1, 3.0, "20240101_120000.jpg")
        assertEquals(listOf(motion), PhotoCompressionPolicy.listed(listOf(motion)))
        val items = runBlocking { f.seed(motion) }
        f.store.files.getValue(items[0].key).writeBytes(samsungMotionPhoto(jpegBytes(200), MotionPhotoFixtures.video(4_096)))
        val runner = f.runner()
        val vm = model(runner, photoCompressor = PhotoCodec(f.app, PhotoFormat.Jpeg))
        assertTrue(vm.deleteOriginals.value)

        vm.compress(items)
        runBlocking { f.settle(runner) }
        until { vm.session.progress.value?.phase == Phase.Done && vm.rows.value[items[0].key] != null }
        assertEquals(0, f.trashed(items[0].key))
        assertEquals(CompressionRow.Failed, vm.rows.value[items[0].key])
        assertTrue(runBlocking { f.rows() }.none { it.saveAttempted || it.replacementKey != null })
        assertEquals(setOf(items[0].key), f.store.files.keys)
        assertEquals(emptyList<Any>(), f.mutations.calls)
    }

    /** The byte check does not stop a plain photo: the real codec still encodes it. */
    @Test
    fun aPlainPhotoStillEncodesThroughTheCodec() {
        val items = runBlocking { f.seed(photo(1, 3.0, "20240101_120000.jpg")) }
        f.store.files.getValue(items[0].key).writeBytes(jpegBytes(200))
        val out = tmp.newFile("out.jpg")
        val mime = runBlocking { PhotoCodec(f.app, PhotoFormat.Jpeg).compress(items[0], PhotoPreset.High, out) }
        assertEquals("image/jpeg", mime)
        assertTrue(out.length() > 0)
    }

    /** An ISO BMFF box: a 4-byte big-endian size, [type], then [payload]. */
    private fun box(type: String, payload: ByteArray): ByteArray {
        val size = payload.size + 8
        return byteArrayOf((size shr 24).toByte(), (size shr 16).toByte(), (size shr 8).toByte(), size.toByte()) +
            type.toByteArray(Charsets.US_ASCII) + payload
    }

    /** [jpeg], then a Samsung trailer: `MotionPhoto_Data`, [video], and a short SEF block ending in `SEFT`. */
    private fun samsungMotionPhoto(jpeg: ByteArray, video: ByteArray): ByteArray =
        jpeg + "MotionPhoto_Data".toByteArray(Charsets.US_ASCII) + video +
            "SEFH".toByteArray(Charsets.US_ASCII) + ByteArray(24) + byteArrayOf(32, 0, 0, 0) + "SEFT".toByteArray(Charsets.US_ASCII)

    /** A real, decodable JPEG with a Pixel Motion Photo XMP APP1 after SOI, and [video] after EOI. */
    private fun decodableMotionPhoto(video: ByteArray): ByteArray {
        val jpeg = jpegBytes(200)
        val xmp = MotionPhotoFixtures.xmp(attrs = """GCamera:MicroVideo="1" GCamera:MicroVideoOffset="${video.size}"""")
        val payload = "http://ns.adobe.com/xap/1.0/\u0000".toByteArray(Charsets.US_ASCII) + xmp.toByteArray(Charsets.UTF_8)
        val size = payload.size + 2
        val app1 = byteArrayOf(0xFF.toByte(), 0xE1.toByte(), (size shr 8).toByte(), size.toByte()) + payload
        return jpeg.copyOfRange(0, 2) + app1 + jpeg.copyOfRange(2, jpeg.size) + video
    }

    @Test
    fun candidateListExcludesKnownAnimationEvenWithShowAll() {
        val gif = photo(1, 9.0, "still-name.jpg", "image/GIF")
        val apng = photo(2, 9.0, "wrong-mime.APNG", "image/png")
        val avifSequence = photo(3, 9.0, mimeType = "image/avif-sequence")
        val webp = photo(4, 9.0, "still.webp", "image/webp")
        val png = photo(5, 9.0, "still.png", "image/png")
        assertEquals(listOf(webp, png), PhotoCompressionPolicy.listed(listOf(gif, apng, avifSequence, webp, png)))
    }

    /** Without Show All: 2 MB or more, not HEIF, AVIF or WebP. SAFE-19: an unknown size is never "large". */
    @Test
    fun withoutShowAllOnlyLargeInefficientPhotosOfKnownSize() {
        assertTrue(PhotoCompressionPolicy.shrinks(photo(1, 2.0)))
        assertFalse(PhotoCompressionPolicy.shrinks(photo(2, 1.99)))
        assertFalse(PhotoCompressionPolicy.shrinks(photo(3, 0.0)))
        listOf("image/heic", "image/heif", "image/avif", "image/webp").forEach {
            assertFalse(it, PhotoCompressionPolicy.shrinks(photo(4, 9.0, mimeType = it)))
        }
        assertTrue(PhotoCompressionPolicy.shrinks(photo(5, 9.0, mimeType = "image/png")))
    }

    @Test
    fun presetsAndTheirStoredIds() {
        assertEquals(PhotoPreset("high", null, 0.8f), PhotoPreset.High)
        assertEquals(PhotoPreset("balanced", 3024, 0.6f), PhotoPreset.Balanced)
        assertEquals(PhotoPreset("space", 2048, 0.5f), PhotoPreset.SpaceSaver)
        assertEquals(PhotoPreset("max-4500000", null, 0.9f, 4_500_000), PhotoPreset.maxSize(4.5))
        assertEquals(listOf(1.0, 2.0, 3.0, 4.5, 5.0, 10.0), PhotoPreset.maxSizesMb)
        PhotoPreset.qualities.forEach { assertEquals(it, PhotoPreset.of(it.id)) }
        assertEquals(PhotoPreset.maxSize(2.0), PhotoPreset.of("max-2000000"))
        assertNull(PhotoPreset.of("medium"))
        assertNull(PhotoPreset.of(null))
    }

    /** iOS `estimateSize`: the quality, times the area when the preset shrinks the photo; a limit is its own guess. */
    @Test
    fun estimateAndWhenItShows() {
        val big = photo(1, 10.0) // 4000 x 3000
        assertEquals(8_000_000, PhotoCompressionPolicy.estimate(big, PhotoPreset.High))
        assertEquals((10_000_000 * 0.6 * (3024.0 / 4000) * (3024.0 / 4000)).toLong(), PhotoCompressionPolicy.estimate(big, PhotoPreset.Balanced))
        assertEquals(2_000_000, PhotoCompressionPolicy.estimate(big, PhotoPreset.maxSize(2.0)))
        assertTrue(PhotoCompressionPolicy.alreadyUnder(photo(2, 1.5), PhotoPreset.maxSize(2.0)))
        assertFalse(PhotoCompressionPolicy.alreadyUnder(photo(3, 0.0), PhotoPreset.maxSize(2.0)))
        assertFalse(PhotoCompressionPolicy.alreadyUnder(big, PhotoPreset.High))

        val heic = photo(4, 10.0, mimeType = "image/heic")
        assertFalse(PhotoCompressionPolicy.showsEstimate(heic, PhotoPreset.High))
        assertTrue(PhotoCompressionPolicy.showsEstimate(heic, PhotoPreset.maxSize(2.0)))
        assertTrue(PhotoCompressionPolicy.showsEstimate(big, PhotoPreset.High))
    }

    @Test
    fun maxSizeSearchFitsAtTheFirstTry() = runBlocking {
        val calls = mutableListOf<Pair<Int, Float>>()
        val fit = fitToSize(2_000_000, 4000, { it }) { edge, q -> calls += edge to q; 1_500_000L }
        assertEquals(1_500_000L, fit)
        assertEquals(listOf(4000 to 0.9f), calls)
    }

    @Test
    fun maxSizeSearchThatCannotFitTriesEveryEdgeAtBothEnds() = runBlocking {
        val calls = mutableListOf<Pair<Int, Float>>()
        assertNull(fitToSize(1_000, 4000, { it }) { edge, q -> calls += edge to q; 5_000L })
        // 4032 is over the photo's own 4000 px, so it is the same edge.
        assertEquals(listOf(4000, 4000, 3024, 3024, 2048, 2048, 1536, 1536, 1024, 1024), calls.map { it.first })
        assertEquals(listOf(0.9f, 0.3f), calls.take(2).map { it.second })
        assertEquals(listOf(1000), searchEdges(1000))
        assertEquals(listOf(6144, 4032, 3024, 2048, 1536, 1024), searchEdges(0))
    }

    /** 0.9 is over, 0.3 fits: 4 halvings keep the highest quality that fits. */
    @Test
    fun maxSizeSearchBisectsTheQuality() = runBlocking {
        val calls = mutableListOf<Float>()
        val fit = fitToSize(500, 4000, { it.second }) { _, q -> calls += q; q to (q * 1000).toLong() }!!
        assertEquals(6, calls.size)
        assertTrue("${fit.first}", fit.first in 0.45f..0.5f && fit.second <= 500)
    }

    /** D6: HEIF when an HEIC or HEVC encoder exists, else JPEG. The copy's MIME type sets its extension. */
    @Test
    fun formatFollowsTheEncoders() {
        assertEquals(PhotoFormat.Heic, PhotoFormat.choose(setOf(MediaFormat.MIMETYPE_VIDEO_HEVC, "video/avc")))
        assertEquals(PhotoFormat.Heic, PhotoFormat.choose(setOf(MediaFormat.MIMETYPE_IMAGE_ANDROID_HEIC)))
        assertEquals(PhotoFormat.Jpeg, PhotoFormat.choose(setOf("video/avc", "image/jpeg")))
        assertEquals("image/heic", PhotoFormat.Heic.mimeType)
        assertEquals("image/jpeg", PhotoFormat.Jpeg.mimeType)
    }

    /** The EXIF block for `HeifWriter.addExifData`: the APP1 `Exif\0\0` segment with the dates. */
    @Test
    fun exifSegmentReadsTheApp1Block() {
        val file = tmp.newFile("a.jpg")
        file.writeBytes(ByteArrayOutputStream().also { Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.JPEG, 80, it) }.toByteArray())
        assertNull("No EXIF yet", exifSegment(file.readBytes()))
        ExifInterface(file).apply { setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL, "2024:05:06 07:08:09") }.saveAttributes()

        val block = exifSegment(file.readBytes())!!
        assertArrayEquals("Exif\u0000\u0000".toByteArray(), block.copyOfRange(0, 6))
        assertTrue(String(block, Charsets.ISO_8859_1).contains("2024:05:06 07:08:09"))
        assertNull(exifSegment(byteArrayOf(1, 2, 3, 4)))
    }

    @Test
    fun sortsRecentlyAddedDateTakenLargest() {
        val a = photo(1, 3.0).copy(dateTakenMs = 300)
        val b = photo(2, 9.0).copy(dateTakenMs = 100)
        val c = photo(3, 5.0).copy(dateTakenMs = 200)
        assertEquals(listOf(c, b, a), PhotoSort.RecentlyAdded.sort(listOf(a, b, c)))
        assertEquals(listOf(a, c, b), PhotoSort.DateTaken.sort(listOf(a, b, c)))
        assertEquals(listOf(b, c, a), PhotoSort.LargestFirst.sort(listOf(a, b, c)))
        assertEquals(PhotoSort.DateTaken, PhotoSort.of("dateTaken"))
        assertEquals(PhotoSort.RecentlyAdded, PhotoSort.of(null))
    }

    /** Show All, the sort in Settings, the switch default from Settings, and the screen state after process death. */
    @Test
    fun showAllSortAndTheDeleteOriginalsDefault() {
        val items = runBlocking { f.seed(photo(1, 3.0), photo(2, 1.0), photo(3, 6.0)) }
        runBlocking { preferences.set(PrefKeys.deletePhotoOriginalsAfterCompression, false) }
        val handle = SavedStateHandle()
        val vm = model(f.runner(), handle)
        until { !vm.deleteOriginals.value }
        assertEquals(listOf(items[2].key, items[0].key), keys(vm))

        vm.setShowAll(true)
        assertEquals(listOf(items[2].key, items[1].key, items[0].key), keys(vm))
        vm.setPhotoSort(PhotoSort.LargestFirst)
        until { vm.photoSort.value == PhotoSort.LargestFirst }
        assertEquals(listOf(items[2].key, items[0].key, items[1].key), keys(vm))

        vm.setDeleteOriginals(true)
        assertTrue(vm.deleteOriginals.value)
        assertEquals("The switch does not write Settings", false, runBlocking { preferences.settings.first() }.deletePhotoOriginalsAfterCompression)

        val again = model(f.runner(), afterProcessDeath(handle))
        assertTrue(again.showAll.value)
        until { again.deleteOriginals.value }
    }

    /** "Check Result Sizes" encodes into the cache and saves nothing: no journal row, no new library item. */
    @Test
    fun checkResultSizesSavesNothing() {
        val items = runBlocking { f.seed(photo(1, 3.0), photo(2, 4.0)) }
        val vm = model(f.runner())
        compressor.cannotFit = setOf(1_000_000)
        vm.setPreset(items[1], PhotoPreset.maxSize(1.0))
        vm.measure(items)
        until { !vm.measuring.value && vm.measured.value.size == 2 }

        assertTrue(vm.measured.value.getValue(PhotoCompressionViewModel.sizeKey(items[0], PhotoPreset.High)) > 0)
        assertEquals("Can't fit", 0L, vm.measured.value.getValue(PhotoCompressionViewModel.sizeKey(items[1], PhotoPreset.maxSize(1.0))))
        assertEquals(emptyList<Any>(), runBlocking { f.rows() })
        assertEquals(items.map { it.key }.toSet(), f.store.files.keys)

        // Sizes already known are not checked again.
        vm.measure(items)
        idleMain()
        assertEquals(2, compressor.calls.size)
    }

    /** A failed size check shows a fixed, translated message: never the exception's text with an internal key. */
    @Test
    fun aFailedSizeCheckShowsAFixedMessage() {
        val items = runBlocking { f.seed(photo(1, 3.0)) }
        val vm = model(f.runner())
        compressor.onCompress = { throw java.io.IOException("Not enough memory to compress ${it.key}") }
        vm.measure(items)
        until { !vm.measuring.value && vm.session.message.value != null }
        assertEquals(CompressionMessage.MeasureFailed, vm.session.message.value)
    }

    /**
     * COMP-07 and SAFE-19: an unknown size never reaches the engine, and neither does a photo already under its limit.
     * A limit the photo cannot reach keeps the original with its reason.
     */
    @Test
    fun unknownSizeAndUnderTheLimitStayBackAndCannotFitKeepsTheOriginal() {
        val items = runBlocking { f.seed(photo(1, 3.0), photo(2, 0.0), photo(3, 4.0), photo(4, 6.0)) }
        val (normal, unknown, under, cannot) = items
        val runner = f.runner()
        val vm = model(runner)
        vm.setPreset(under, PhotoPreset.maxSize(5.0))
        vm.setPreset(cannot, PhotoPreset.maxSize(1.0))
        compressor.cannotFit = setOf(1_000_000)
        vm.compress(items)
        runBlocking { f.settle(runner) }
        until { vm.rows.value.size == 4 && vm.session.progress.value?.phase == Phase.Done }

        assertEquals(listOf(cannot.key, normal.key), compressor.calls.map { it.first })
        assertEquals(
            mapOf(
                normal.key to CompressionRow.Completed,
                unknown.key to CompressionRow.KeptOriginal(KeepReason.SizeUnknown),
                under.key to CompressionRow.KeptOriginal(KeepReason.AlreadyUnder, 5_000_000),
                cannot.key to CompressionRow.KeptOriginal(KeepReason.CannotFit),
            ),
            vm.rows.value,
        )
        assertEquals(listOf("max-1000000" to CompressionOutcome.Skipped, "high" to CompressionOutcome.Completed), runBlocking { f.rows() }.map { it.preset to it.outcome })
    }

    /** COMP-16 and own copies: after a batch the original and its copy leave the list. */
    @Test
    fun compressedOriginalsAndTheAppsCopiesAreNotListed() {
        val items = runBlocking { f.seed(photo(1, 3.0), photo(2, 4.0)) }
        val runner = f.runner()
        val vm = model(runner)
        vm.setDeleteOriginals(false)
        vm.compress(items.take(1))
        runBlocking { f.settle(runner) }
        vm.setShowAll(true)
        vm.reload()
        until { keys(vm) == listOf(items[1].key) }
        val copy = runBlocking { f.rows() }.single().replacementKey!!
        assertTrue(copy !in keys(vm))
    }

    /** COMP-08 through the screen's Cancel: the encode stops, nothing is saved, and the row has no state. */
    @Test
    fun cancelBeforeTheSwapSavesNothing() {
        val items = runBlocking { f.seed(photo(1, 3.0)) }
        val runner = f.runner()
        val vm = model(runner)
        val started = CompletableDeferred<Unit>()
        compressor.onCompress = { started.complete(Unit); awaitCancellation() }
        vm.compress(items)
        runBlocking { withTimeout(5_000) { started.await() } }
        until { vm.rows.value[items[0].key] is CompressionRow.Exporting }

        vm.stop()
        runBlocking { f.settle(runner) }
        until { vm.session.progress.value?.phase == Phase.Done }
        assertNull(vm.rows.value[items[0].key])
        assertEquals(listOf(CompressionOutcome.Skipped), runBlocking { f.rows() }.map { it.outcome })
        assertTrue(runBlocking { f.rows() }.none { it.saveAttempted || it.replacementKey != null })
        assertEquals(setOf(items[0].key), f.store.files.keys)
        assertEquals(emptyList<Any>(), f.mutations.calls)
    }
}
