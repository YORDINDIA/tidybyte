package com.sakshammittal.tidybyte.feature.cleanup.videocompression

import androidx.lifecycle.SavedStateHandle
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sakshammittal.tidybyte.core.data.db.CompressionOutcome
import com.sakshammittal.tidybyte.core.data.prefs.PrefKeys
import com.sakshammittal.tidybyte.core.data.prefs.Preferences
import com.sakshammittal.tidybyte.core.media.api.MediaItem
import com.sakshammittal.tidybyte.core.media.delete.CleanupDeleteFlow
import com.sakshammittal.tidybyte.core.work.compression.CompressionFixture
import com.sakshammittal.tidybyte.core.work.compression.CompressionProgress.Phase
import com.sakshammittal.tidybyte.core.work.compression.CompressionRunner
import com.sakshammittal.tidybyte.core.work.compression.EncodeResult
import com.sakshammittal.tidybyte.fakes.FakeCleanupLedger
import com.sakshammittal.tidybyte.fakes.FakeMediaMutations
import com.sakshammittal.tidybyte.fakes.mediaItem
import com.sakshammittal.tidybyte.fakes.testPreferences
import com.sakshammittal.tidybyte.feature.cleanup.common.CompressionMessage
import com.sakshammittal.tidybyte.feature.cleanup.common.CompressionRow
import com.sakshammittal.tidybyte.feature.cleanup.common.ItemSort
import com.sakshammittal.tidybyte.feature.cleanup.common.KeepReason
import com.sakshammittal.tidybyte.feature.cleanup.common.afterProcessDeath
import com.sakshammittal.tidybyte.feature.cleanup.common.idleMain
import java.io.File
import java.io.IOException
import kotlin.math.max
import kotlin.math.min
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith

/** AND-35 (PRD §3.3, D5): the presets and COMP-10, the estimate, the sorts, the codec, and the ViewModel on the engine. */
@RunWith(AndroidJUnit4::class)
class VideoCompressionTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val f = CompressionFixture()
    private val prefsScope = CoroutineScope(Dispatchers.IO + Job())
    private val preferences: Preferences by lazy { testPreferences(tmp.root, prefsScope) }
    private val appScope = CoroutineScope(Dispatchers.Unconfined + Job())
    private val fraction = MutableStateFlow<Float?>(null)

    @After
    fun tearDown() {
        f.close()
        prefsScope.cancel()
        appScope.cancel()
    }

    /** Writes 1 KB of MP4 bytes. [onTranscode] runs first: suspend in it to hold the export, throw to fail it. */
    private class FakeTranscoder(var onTranscode: suspend (MediaItem) -> Unit = {}, var nothing: Set<String> = emptySet()) : VideoTranscoder {
        val calls = mutableListOf<Pair<String, VideoTarget>>()

        override suspend fun transcode(original: MediaItem, target: VideoTarget, out: File): EncodeResult? {
            calls += original.key to target
            onTranscode(original)
            if (original.key in nothing) return null
            out.writeBytes(ByteArray(1_000))
            return EncodeResult("video/mp4")
        }
    }

    private val transcoder = FakeTranscoder()

    private fun model(runner: CompressionRunner, handle: SavedStateHandle = SavedStateHandle()) = VideoCompressionViewModel(
        handle, f.repo, CleanupDeleteFlow(f.repo, f.access, f.mutations, FakeCleanupLedger()), appScope, runner, preferences,
        transcoder, fraction,
    ).also { vm -> until { vm.visible.value != null } }

    /** The DataStore and the journal answer on IO; the ViewModel takes them on the main looper. */
    private fun until(check: () -> Boolean) {
        val end = System.currentTimeMillis() + 5_000
        while (!check()) {
            check(System.currentTimeMillis() < end) { "Timed out" }
            idleMain()
            Thread.sleep(5)
        }
    }

    private fun keys(vm: VideoCompressionViewModel): List<String> {
        idleMain()
        return vm.visible.value.orEmpty().map { it.key }
    }

    private fun video(id: Long, mb: Double, width: Int = 1920, height: Int = 1080, seconds: Double = 10.0) =
        mediaItem(id, "VID_$id.mp4", mimeType = "video/mp4", sizeBytes = (mb * 1_000_000).toLong(), dateTakenMs = 1_600_000_000_000 + id)
            .copy(width = width, height = height, durationMs = (seconds * 1000).toLong())

    @Test
    fun presetsAndTheirStoredIds() {
        assertEquals(listOf("1080p", "720p", "480p"), VideoPreset.entries.map { it.id })
        assertEquals(listOf(1920, 1280, 640), VideoPreset.entries.map { it.longEdge })
        assertEquals(listOf(8_000_000, 4_000_000, 2_000_000), VideoPreset.entries.map { it.bitrate })
        VideoPreset.entries.forEach { assertEquals(it, VideoPreset.of(it.id)) }
        assertEquals(VideoPreset.Hd1080, VideoPreset.of(null))
        assertEquals(VideoPreset.Hd1080, VideoPreset.of("medium"))
    }

    /** COMP-10 on fixed cases: the iOS fallback to the first preset the source reaches, and an even short side. */
    @Test
    fun effectivePresetAndTargetCases() {
        fun case(w: Int, h: Int, selected: VideoPreset) = VideoCompressionPolicy.target(video(1, 50.0, w, h), selected).let { it.preset to it.shortSide }
        assertEquals(VideoPreset.Hd1080 to 1080, case(3840, 2160, VideoPreset.Hd1080))
        assertEquals(VideoPreset.Hd720 to 720, case(3840, 2160, VideoPreset.Hd720))
        assertEquals(VideoPreset.Sd480 to 360, case(3840, 2160, VideoPreset.Sd480))
        assertEquals("Same size: no scale", VideoPreset.Hd1080 to null, case(1920, 1080, VideoPreset.Hd1080))
        assertEquals("Portrait", VideoPreset.Hd720 to 720, case(1080, 1920, VideoPreset.Hd720))
        assertEquals("720p source at 1080p", VideoPreset.Hd720 to null, case(1280, 720, VideoPreset.Hd1080))
        assertEquals("720p source at 720p: no scale (SPIKES Pass 3 item 4)", VideoPreset.Hd720 to null, case(1280, 720, VideoPreset.Hd720))
        assertEquals(VideoPreset.Sd480 to null, case(640, 360, VideoPreset.Hd1080))
        assertEquals("Under every preset", VideoPreset.Sd480 to null, case(320, 240, VideoPreset.Hd1080))
        assertEquals("Unknown size", VideoPreset.Sd480 to null, case(0, 0, VideoPreset.Hd720))
        assertEquals("562 * 640 / 1000 = 359.7, made even", VideoPreset.Sd480 to 358, case(1000, 562, VideoPreset.Hd1080))
    }

    /** COMP-10 on a matrix: never a larger preset, a larger frame or more bits than the source. */
    @Test
    fun effectivePresetNeverRaisesTheSizeOrTheBitrate() {
        val sizes = listOf(3840 to 2160, 2160 to 3840, 1920 to 1080, 1280 to 720, 1000 to 562, 640 to 360, 320 to 240, 0 to 0)
        val files = listOf(50.0 to 10.0, 2.0 to 10.0, 0.0 to 10.0, 9.0 to 0.0, 1.0 to 0.5)
        for ((w, h) in sizes) for ((mb, seconds) in files) for (selected in VideoPreset.entries) {
            val item = video(1, mb, w, h, seconds)
            val t = VideoCompressionPolicy.target(item, selected)
            val name = "${w}x$h $mb MB ${seconds}s at ${selected.id}: $t"
            assertTrue(name, t.preset.ordinal >= selected.ordinal)
            assertTrue(name, t.bitrate <= t.preset.bitrate)
            VideoCompressionPolicy.sourceBitrate(item)?.let { assertTrue(name, t.bitrate <= it) }
            assertTrue(name, t.bitrate > 0)
            val short = min(w, h)
            val long = max(w, h)
            if (t.shortSide == null) {
                assertTrue(name, long <= t.preset.longEdge)
            } else {
                assertTrue(name, t.shortSide!! < short && t.shortSide!! % 2 == 0)
                assertTrue(name, t.shortSide!!.toLong() * long / short <= t.preset.longEdge)
            }
        }
    }

    /** iOS `estimateSize` on the capped bitrate: the export's bitrate / 8 x whole seconds, at least 1. */
    @Test
    fun estimateIsTheBitrateTimesTheLength() {
        assertEquals(10_000_000, VideoCompressionPolicy.estimate(video(1, 50.0), VideoPreset.Hd1080))
        assertEquals(5_000_000, VideoCompressionPolicy.estimate(video(1, 50.0), VideoPreset.Hd720))
        assertEquals("Capped at the source bitrate (1.6 Mbit/s)", 2_000_000, VideoCompressionPolicy.estimate(video(1, 2.0), VideoPreset.Hd1080))
        assertEquals("After the fallback", 5_000_000, VideoCompressionPolicy.estimate(video(1, 50.0, 1280, 720), VideoPreset.Hd1080))
        assertEquals("Under 1 s counts as 1 s", 250_000, VideoCompressionPolicy.estimate(video(1, 9.0, seconds = 0.5), VideoPreset.Sd480))
        assertEquals(1_600_000L, VideoCompressionPolicy.sourceBitrate(video(1, 2.0)))
        // COMP-10: the row promises a saving only when the export is under the source (a capped source shows none).
        assertTrue(VideoCompressionPolicy.showsEstimate(video(1, 50.0), VideoPreset.Hd1080))
        assertFalse("A 2 MB, 10 s source at 1.6 Mbit/s", VideoCompressionPolicy.showsEstimate(video(1, 2.0), VideoPreset.Hd1080))
        assertFalse("Rounding: 9.998 s, the export is the source", VideoCompressionPolicy.showsEstimate(video(1, 2.0, seconds = 9.999), VideoPreset.Hd1080))
        assertFalse("Unknown length", VideoCompressionPolicy.showsEstimate(video(1, 2.0, seconds = 0.0), VideoPreset.Hd1080))
        assertNull(VideoCompressionPolicy.sourceBitrate(video(1, 0.0)))
        assertNull(VideoCompressionPolicy.sourceBitrate(video(1, 2.0, seconds = 0.0)))
    }

    /** D5: HEVC when the device can encode it, else H.264. */
    @Test
    fun codecIsHevcWhenThereIsAnEncoderElseH264() {
        assertEquals("video/hevc", videoMimeType(setOf("video/avc", "video/hevc")))
        assertEquals("video/avc", videoMimeType(setOf("video/avc", "image/jpeg")))
        assertEquals("video/avc", videoMimeType(emptySet()))
    }

    @Test
    fun sortsLargestNewestOldestLongest() {
        val items = runBlocking {
            f.seed(
                video(1, 30.0, seconds = 20.0).copy(dateTakenMs = 300),
                video(2, 90.0, seconds = 5.0).copy(dateTakenMs = 100),
                video(3, 50.0, seconds = 60.0).copy(dateTakenMs = 200),
            )
        }
        val (a, b, c) = items.map { it.key }
        assertEquals(listOf(ItemSort.Largest, ItemSort.Newest, ItemSort.Oldest, ItemSort.Longest), VideoCompressionPolicy.sorts)
        val vm = model(f.runner())
        assertEquals("Largest by default", listOf(b, c, a), keys(vm))
        mapOf(ItemSort.Newest to listOf(a, c, b), ItemSort.Oldest to listOf(b, c, a), ItemSort.Longest to listOf(c, a, b)).forEach { (sort, order) ->
            vm.setSort(sort)
            until { keys(vm) == order }
        }
    }

    /**
     * Every row state of one batch: Waiting, Exporting with its fraction, Copy saved, then Completed, Failed and
     * "No savings". COMP-07 and SAFE-19: an unknown size never reaches the engine. COMP-11: one summary.
     */
    @Test
    fun everyRowState() {
        val items = runBlocking { f.seed(video(1, 50.0), video(2, 40.0), video(3, 30.0), video(4, 20.0), video(5, 10.0), video(6, 0.0)) }
        val (saved, held, waiting, failing, nothing) = items
        val unknown = items[5]
        val runner = f.runner()
        val vm = model(runner)
        val started = CompletableDeferred<Unit>()
        val hold = CompletableDeferred<Unit>()
        transcoder.nothing = setOf(nothing.key)
        transcoder.onTranscode = {
            when (it.key) {
                held.key -> { started.complete(Unit); hold.await() }
                failing.key -> throw IOException("encoder died")
            }
        }
        vm.compress(items)
        runBlocking { withTimeout(5_000) { started.await() } }
        fraction.value = 0.5f
        until { vm.rows.value[saved.key] == CompressionRow.CopySaved && vm.rows.value[held.key] == CompressionRow.Exporting(0.5f) }
        assertEquals(CompressionRow.Waiting, vm.rows.value[waiting.key])
        assertEquals(CompressionRow.Waiting, vm.rows.value[failing.key])
        assertEquals(CompressionRow.KeptOriginal(KeepReason.SizeUnknown), vm.rows.value[unknown.key])

        hold.complete(Unit)
        runBlocking { f.settle(runner) }
        until { vm.session.progress.value?.phase == Phase.Done && vm.rows.value.size == 6 }
        assertEquals(
            mapOf(
                saved.key to CompressionRow.Completed,
                held.key to CompressionRow.Completed,
                waiting.key to CompressionRow.Completed,
                failing.key to CompressionRow.Failed,
                nothing.key to CompressionRow.KeptOriginal(KeepReason.NoSavings),
                unknown.key to CompressionRow.KeptOriginal(KeepReason.SizeUnknown),
            ),
            vm.rows.value,
        )
        assertEquals(items.take(5).map { it.key }, transcoder.calls.map { it.first })
        until { vm.session.message.value != null }
        assertEquals(CompressionMessage.Summary(3, 1), vm.session.message.value)
        assertEquals(listOf(FakeMediaMutations.Call.Trash(setOf(saved.key, held.key, waiting.key))), f.mutations.calls)
    }

    /** A declined trash keeps both versions, and the kept-originals dialog lists them. */
    @Test
    fun aDeclineKeepsBothVersions() {
        val items = runBlocking { f.seed(video(1, 50.0)) }
        val runner = f.runner()
        val vm = model(runner)
        f.mutations.declined = true
        vm.compress(items)
        runBlocking { f.settle(runner) }
        until { vm.session.progress.value?.phase == Phase.Done && vm.session.kept.value.isNotEmpty() }
        assertEquals(CompressionRow.KeptOriginal(KeepReason.BothVersions), vm.rows.value[items[0].key])
        assertEquals(listOf(items[0].key), vm.session.kept.value.map { it.originalKey })
    }

    /**
     * The default preset comes from Settings, a row's own choice and the bar's choice for all marks override it,
     * and the export and the journal use the preset after the COMP-10 fallback.
     */
    @Test
    fun theExportAndTheJournalUseTheEffectivePreset() {
        runBlocking { preferences.set(PrefKeys.defaultCompressionPreset, "720p") }
        val items = runBlocking { f.seed(video(1, 50.0, 3840, 2160), video(2, 40.0, 1280, 720), video(3, 2.0, 640, 360)) }
        val (uhd, hd, low) = items
        val runner = f.runner()
        val vm = model(runner)
        until { vm.presets.value.default == VideoPreset.Hd720 }
        vm.setPreset(hd, VideoPreset.Hd1080)
        vm.setPreset(listOf(low), VideoPreset.Hd1080)
        // At once: the tap reads the choices made just before it.
        vm.compress(items)
        runBlocking { f.settle(runner) }

        assertEquals(
            listOf(
                uhd.key to VideoTarget(VideoPreset.Hd720, 720, 4_000_000),
                hd.key to VideoTarget(VideoPreset.Hd720, null, 4_000_000),
                low.key to VideoTarget(VideoPreset.Sd480, null, 1_600_000),
            ),
            transcoder.calls,
        )
        assertEquals(listOf("720p", "720p", "480p"), runBlocking { f.rows() }.map { it.preset })
        until { items.map { vm.presets.value.of(it) } == listOf(VideoPreset.Hd720, VideoPreset.Hd1080, VideoPreset.Hd1080) }
    }

    /** The switch defaults from Settings, does not write them, and outlives a process death. Off: copy only. */
    @Test
    fun deleteOriginalsDefaultsFromSettings() {
        val items = runBlocking { f.seed(video(1, 50.0)) }
        runBlocking { preferences.set(PrefKeys.deletePhotoOriginalsAfterCompression, false) }
        val handle = SavedStateHandle()
        val runner = f.runner()
        val vm = model(runner, handle)
        until { !vm.deleteOriginals.value }
        vm.compress(items)
        runBlocking { f.settle(runner) }
        assertEquals(listOf(CompressionOutcome.Kept to false), runBlocking { f.rows() }.map { it.outcome to it.deletesOriginal })
        assertEquals(emptyList<Any>(), f.mutations.calls)

        vm.setDeleteOriginals(true)
        assertTrue(vm.deleteOriginals.value)
        assertFalse("The switch does not write Settings", runBlocking { preferences.settings.first() }.deletePhotoOriginalsAfterCompression)
        val again = model(f.runner(), afterProcessDeath(handle))
        until { again.deleteOriginals.value }
    }

    /** COMP-16 and own copies: after a batch the original and its copy leave the list. Photos are never listed. */
    @Test
    fun compressedOriginalsTheAppsCopiesAndPhotosAreNotListed() {
        val items = runBlocking { f.seed(video(1, 50.0), video(2, 40.0), mediaItem(3, sizeBytes = 9_000_000)) }
        val runner = f.runner()
        val vm = model(runner)
        assertEquals(items.take(2).map { it.key }, keys(vm))
        vm.setDeleteOriginals(false)
        vm.compress(items.take(1))
        runBlocking { f.settle(runner) }
        vm.reload()
        until { keys(vm) == listOf(items[1].key) }
    }

    /** A start refused as Busy leaves the rows of the batch that runs as they are. */
    @Test
    fun aBusyStartKeepsTheRunningBatchRows() {
        val (held, waiting, other) = runBlocking { f.seed(video(1, 50.0), video(2, 40.0), video(3, 30.0)) }
        val runner = f.runner()
        val vm = model(runner)
        val started = CompletableDeferred<Unit>()
        val hold = CompletableDeferred<Unit>()
        transcoder.onTranscode = { if (it.key == held.key) { started.complete(Unit); hold.await() } }
        vm.compress(listOf(held, waiting))
        runBlocking { withTimeout(5_000) { started.await() } }
        until { vm.rows.value[waiting.key] == CompressionRow.Waiting && vm.rows.value[held.key] is CompressionRow.Exporting }

        vm.compress(listOf(other))
        until { vm.session.message.value == CompressionMessage.Busy }
        idleMain()
        assertEquals(CompressionRow.Waiting, vm.rows.value[waiting.key])
        assertEquals(CompressionRow.Exporting(null), vm.rows.value[held.key])
        assertNull(vm.rows.value[other.key])

        hold.complete(Unit)
        runBlocking { f.settle(runner) }
        until { vm.rows.value[waiting.key] == CompressionRow.Completed }
    }

    /** A screen opened again builds a new transcoder while the batch runs on the old one: both see one progress. */
    @Test
    fun everyTranscoderSharesTheExportProgress() {
        val first = Media3Transcoder(f.app) { _, _ -> emptySet() }
        val reopened = Media3Transcoder(f.app) { _, _ -> emptySet() }
        assertSame(first.fraction, reopened.fraction)
    }

    /** COMP-08 through the screen's Cancel: the export stops, nothing is saved, and the row has no state. */
    @Test
    fun cancelSavesNothing() {
        val items = runBlocking { f.seed(video(1, 50.0)) }
        val runner = f.runner()
        val vm = model(runner)
        val started = CompletableDeferred<Unit>()
        transcoder.onTranscode = { started.complete(Unit); awaitCancellation() }
        vm.compress(items)
        runBlocking { withTimeout(5_000) { started.await() } }
        until { vm.rows.value[items[0].key] is CompressionRow.Exporting }

        vm.stop()
        runBlocking { f.settle(runner) }
        until { vm.session.progress.value?.phase == Phase.Done }
        assertNull(vm.rows.value[items[0].key])
        assertEquals(listOf(CompressionOutcome.Skipped), runBlocking { f.rows() }.map { it.outcome })
        assertEquals(setOf(items[0].key), f.store.files.keys)
        assertEquals(emptyList<Any>(), f.mutations.calls)
    }
}
