package com.sakshammittal.tidybyte.feature.cleanup.motionphotos

import androidx.lifecycle.SavedStateHandle
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sakshammittal.tidybyte.core.analysis.api.MotionPhotoInfo
import com.sakshammittal.tidybyte.core.data.db.CompressionMediaType
import com.sakshammittal.tidybyte.core.media.api.MediaItem
import com.sakshammittal.tidybyte.core.media.api.MediaRepository
import com.sakshammittal.tidybyte.core.media.delete.CleanupDeleteFlow
import com.sakshammittal.tidybyte.core.work.compression.CompressionFixture
import com.sakshammittal.tidybyte.core.work.compression.CompressionRunner
import com.sakshammittal.tidybyte.core.work.compression.EncodeResult
import com.sakshammittal.tidybyte.core.work.compression.Encoder
import com.sakshammittal.tidybyte.core.work.compression.jpegBytes
import com.sakshammittal.tidybyte.feature.cleanup.common.CompressionRow
import com.sakshammittal.tidybyte.feature.cleanup.common.KeepReason
import com.sakshammittal.tidybyte.feature.cleanup.common.idleMain
import com.sakshammittal.tidybyte.fakes.FakeAnalysisEngine
import com.sakshammittal.tidybyte.fakes.FakeCleanupLedger
import com.sakshammittal.tidybyte.fakes.FakeMediaRepository
import com.sakshammittal.tidybyte.fakes.mediaItem
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MotionPhotoConvertTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val f = CompressionFixture()
    private val appScope = CoroutineScope(Dispatchers.Unconfined + Job())
    private val analysis = FakeAnalysisEngine()
    private val encoder = FakeMotionEncoder()

    @After
    fun tearDown() {
        f.close()
        appScope.cancel()
    }

    /** Writes a small still, or throws when [fail] is set. Records each key it is asked to convert. */
    private class FakeMotionEncoder : Encoder {
        override val mediaType = CompressionMediaType.MotionPhoto
        val calls = mutableListOf<String>()
        var fail = false

        /** Set before a convert to keep the encoder running until the test releases it. */
        var hold: CompletableDeferred<Unit>? = null

        override fun preset(item: MediaItem) = "still"

        override suspend fun encode(original: MediaItem, out: File): EncodeResult? {
            calls += original.key
            hold?.await()
            if (fail) throw IOException("cannot read the original")
            out.writeBytes(jpegBytes(40))
            return EncodeResult("image/jpeg")
        }
    }

    private fun model(
        runner: CompressionRunner,
        media: MediaRepository = f.repo,
        optIn: Boolean = true,
        preview: suspend (MediaItem, MotionPhotoInfo) -> File = { item, info ->
            File(tmp.root, "preview.mp4").apply { writeBytes(ByteArray(info.videoLength.toInt()) { item.id.toByte() }) }
        },
        removeConvertedMarks: suspend (Set<String>) -> Unit = {},
    ) = MotionPhotoViewModel(
        SavedStateHandle(), media, CleanupDeleteFlow(f.repo, f.access, f.mutations, FakeCleanupLedger()), appScope, runner, encoder, analysis,
        preview,
        removeConvertedMarks,
    ).also { if (optIn) it.setDeleteOriginals(true) }

    /** The DataStore, the journal and the parser answer on other threads; the ViewModel takes them on the main looper. */
    private fun until(check: () -> Boolean) {
        val end = System.currentTimeMillis() + 20_000
        while (!check()) {
            check(System.currentTimeMillis() < end) { "Timed out" }
            idleMain()
            Thread.sleep(5)
        }
    }

    private fun motion(id: Long, name: String, sizeBytes: Long = 4_000_000) =
        mediaItem(id, name, mimeType = "image/jpeg", sizeBytes = sizeBytes, dateTakenMs = 1_600_000_000_000 + id)

    private fun info(videoLength: Long) = MotionPhotoInfo(videoOffsetFromEnd = videoLength, videoLength = videoLength, presentationTimestampUs = null)

    @Test
    fun onlyNameCandidatesThatTheParserConfirmsAreListed() {
        val (confirmed, unconfirmed, plain) = runBlocking {
            f.seed(motion(1, "PXL_1.MP.jpg"), motion(2, "MVIMG_2.jpg"), motion(3, "IMG_3.jpg"))
        }
        analysis.motionPhotos[confirmed.key] = info(3_200_000)
        val vm = model(f.runner())
        until { vm.visible.value?.map { it.key } == listOf(confirmed.key) }
        assertEquals(listOf(confirmed.key), vm.visible.value!!.map { it.key })
        assertFalse(unconfirmed.key in vm.infos.value)
        assertFalse(plain.key in vm.infos.value)
    }

    @Test
    fun theEstimateIsTheVideoLength() {
        val (confirmed) = runBlocking { f.seed(motion(1, "PXL_1.MP.jpg")) }
        analysis.motionPhotos[confirmed.key] = info(3_200_000)
        val vm = model(f.runner())
        until { vm.infos.value.containsKey(confirmed.key) }
        assertEquals(3_200_000L, vm.infos.value.getValue(confirmed.key).videoLength)
    }

    @Test
    fun convertRunsOnlyTheConfirmedItemsAndCompletesThem() {
        val (confirmed, unconfirmed) = runBlocking { f.seed(motion(1, "PXL_1.MP.jpg"), motion(2, "MVIMG_2.jpg")) }
        analysis.motionPhotos[confirmed.key] = info(3_200_000)
        val runner = f.runner()
        val vm = model(runner)
        until { vm.infos.value.containsKey(confirmed.key) }
        vm.convert(listOf(confirmed, unconfirmed))
        runBlocking { f.settle(runner) }
        until { vm.rows.value[confirmed.key] == CompressionRow.Completed }
        assertEquals(listOf(confirmed.key), encoder.calls)
    }

    /** Each converted key leaves the review deck once, not again at every later step of the batch. */
    @Test
    fun eachConvertedKeyLeavesTheReviewDeckOnce() {
        val items = runBlocking { f.seed(motion(1, "PXL_1.MP.jpg", 6_000_000), motion(2, "PXL_2.MP.jpg", 5_000_000), motion(3, "PXL_3.MP.jpg")) }
        items.forEach { analysis.motionPhotos[it.key] = info(1_000_000) }
        val removed = mutableListOf<String>()
        val runner = f.runner()
        val vm = model(runner, optIn = false, removeConvertedMarks = { removed += it })
        until { vm.infos.value.size == 3 }
        vm.convert(items)
        runBlocking { f.settle(runner) }
        until { removed.toSet() == items.map { it.key }.toSet() }
        idleMain()
        assertEquals(items.map { it.key }.sorted(), removed.sorted())
    }

    @Test
    fun byDefaultTheToolSavesAStillAndKeepsTheOriginal() {
        val (confirmed) = runBlocking { f.seed(motion(1, "PXL_1.MP.jpg")) }
        analysis.motionPhotos[confirmed.key] = info(3_200_000)
        val runner = f.runner()
        val vm = model(runner, optIn = false)
        assertFalse(vm.deleteOriginals.value)
        until { vm.infos.value.containsKey(confirmed.key) }
        vm.convert(listOf(confirmed))
        runBlocking { f.settle(runner) }
        until { vm.rows.value[confirmed.key] == CompressionRow.KeptOriginal(KeepReason.BothVersions) }
        assertEquals(0, f.trashed(confirmed.key))
        assertTrue(f.mutations.calls.isEmpty())
    }

    @Test
    fun convertAllSkipsPhotosWhoseStillWasKeptAndClearsTheirSelection() {
        val (first, second) = runBlocking { f.seed(motion(1, "PXL_1.MP.jpg"), motion(2, "PXL_2.MP.jpg")) }
        listOf(first, second).forEach { analysis.motionPhotos[it.key] = info(3_200_000) }
        val runner = f.runner()
        val vm = model(runner, optIn = false)
        until { vm.visible.value?.size == 2 }
        vm.toggle(first)
        vm.convert(listOf(first))
        runBlocking { f.settle(runner) }
        until { vm.rows.value[first.key].hasStill && vm.selection.value.keys.isEmpty() }
        vm.toggle(first)
        assertTrue(vm.selection.value.keys.isEmpty())
        vm.convertAll()
        runBlocking { f.settle(runner) }
        until { vm.rows.value[second.key].hasStill }
        assertTrue(vm.rows.value[first.key].hasStill)
        vm.convertAll()
        assertEquals(listOf(first.key, second.key), encoder.calls)
        assertTrue(f.mutations.calls.isEmpty())
    }

    /** SAFE-08: a declined trash keeps the original and the row offers Retry, which asks for the consent again. */
    @Test
    fun aDeclinedTrashKeepsTheOriginalAndRetryTrashesIt() {
        val (confirmed) = runBlocking { f.seed(motion(1, "PXL_1.MP.jpg")) }
        analysis.motionPhotos[confirmed.key] = info(3_200_000)
        val runner = f.runner()
        val vm = model(runner)
        until { vm.infos.value.containsKey(confirmed.key) }
        f.mutations.declined = true
        vm.convert(listOf(confirmed))
        runBlocking { f.settle(runner) }
        until { vm.session.kept.value.isNotEmpty() }
        assertEquals(CompressionRow.KeptOriginal(KeepReason.BothVersions), vm.rows.value[confirmed.key])
        f.mutations.declined = false
        vm.session.tryAgain()
        runBlocking { f.settle(runner) }
        until { vm.rows.value[confirmed.key] == CompressionRow.Completed }
    }

    /** SAFE-04: the original leaves the library through the runner's one trash consent. Nothing is deleted. */
    @Test
    fun safe04_aConvertTrashesTheOriginalThroughTheRunnerAndDeletesNothing() {
        val (confirmed) = runBlocking { f.seed(motion(1, "PXL_1.MP.jpg")) }
        analysis.motionPhotos[confirmed.key] = info(3_200_000)
        val runner = f.runner()
        val vm = model(runner)
        until { vm.infos.value.containsKey(confirmed.key) }
        vm.convert(listOf(confirmed))
        runBlocking { f.settle(runner) }
        until { vm.rows.value[confirmed.key] == CompressionRow.Completed }
        assertEquals(1, f.mutations.calls.size)
        assertEquals(1, f.trashed(confirmed.key))
        assertTrue(f.store.deleted.isEmpty())
    }

    @Test
    fun aFailedConversionShowsFailed() {
        val (confirmed) = runBlocking { f.seed(motion(1, "PXL_1.MP.jpg")) }
        analysis.motionPhotos[confirmed.key] = info(3_200_000)
        encoder.fail = true
        val runner = f.runner()
        val vm = model(runner)
        until { vm.infos.value.containsKey(confirmed.key) }
        vm.convert(listOf(confirmed))
        runBlocking { f.settle(runner) }
        until { vm.rows.value[confirmed.key] == CompressionRow.Failed }
    }

    @Test
    fun onlyNameRuleCandidatesAreListed() {
        val plain = motion(1, "IMG_1.jpg")
        val candidate = motion(2, "PXL_2.MP.jpg")
        val video = mediaItem(4, "PXL_4.MP.mp4", mimeType = "video/mp4")
        assertEquals(listOf(candidate), MotionPhotoPolicy.listed(listOf(plain, candidate, video)))
    }

    /** Bug 7: the original leaves the library after the convert. The row stays, Done, until a fresh load, and it cannot be selected or converted again. */
    @Test
    fun aConvertedRowStaysListedUntilAFreshLoadAndCannotBeSelectedAgain() {
        val (confirmed, other) = runBlocking { f.seed(motion(1, "PXL_1.MP.jpg"), motion(2, "PXL_2.MP.jpg")) }
        analysis.motionPhotos[confirmed.key] = info(3_200_000)
        analysis.motionPhotos[other.key] = info(3_200_000)
        val library = FakeMediaRepository(listOf(confirmed, other))
        val runner = f.runner()
        val vm = model(runner, library)
        until { vm.visible.value?.size == 2 }
        vm.convert(listOf(confirmed))
        runBlocking { f.settle(runner) }
        until { vm.rows.value[confirmed.key] == CompressionRow.Completed }
        // Both originals leave the library. The query reruns asynchronously, so each wait below is true only after it.
        runBlocking { library.emitChange(removedKeys = setOf(confirmed.key, other.key)) }
        until { vm.visible.value?.map { it.key } == listOf(confirmed.key) }
        assertEquals(3_200_000L, vm.infos.value.getValue(confirmed.key).videoLength)
        vm.toggle(confirmed)
        assertTrue(vm.selection.value.keys.isEmpty())
        vm.convert(listOf(confirmed))
        runBlocking { f.settle(runner) }
        assertEquals(listOf(confirmed.key), encoder.calls)
        vm.reload()
        until { vm.visible.value.orEmpty().isEmpty() }
    }

    /** The original can leave the library while the convert still runs. The row must still come back as Done. */
    @Test
    fun aRowThatCompletesAfterTheOriginalLeftTheLibraryIsStillListed() {
        val (confirmed) = runBlocking { f.seed(motion(1, "PXL_1.MP.jpg")) }
        analysis.motionPhotos[confirmed.key] = info(3_200_000)
        val library = FakeMediaRepository(listOf(confirmed))
        val runner = f.runner()
        val vm = model(runner, library)
        until { vm.visible.value?.size == 1 }
        // Without the hold the convert can finish before the removal, and the row never leaves the list.
        encoder.hold = CompletableDeferred()
        vm.convert(listOf(confirmed))
        runBlocking { library.emitChange(removedKeys = setOf(confirmed.key)) }
        until { vm.visible.value?.isEmpty() == true }
        encoder.hold!!.complete(Unit)
        runBlocking { f.settle(runner) }
        until { vm.rows.value[confirmed.key] == CompressionRow.Completed }
        until { vm.visible.value?.map { it.key } == listOf(confirmed.key) }
    }

    /** A revoked grant throws SecurityException from the file open. The play fails with a message instead of a crash. */
    @Test
    fun aPreviewThatThrowsAnyExceptionShowsThePlayError() {
        val (confirmed) = runBlocking { f.seed(motion(1, "PXL_1.MP.jpg")) }
        analysis.motionPhotos[confirmed.key] = info(3_200_000)
        val vm = model(f.runner(), preview = { _, _ -> throw SecurityException("grant revoked") })
        until { vm.infos.value.containsKey(confirmed.key) }
        vm.play(confirmed)
        until { vm.playError.value }
        assertEquals(null, vm.playingFile.value)
    }

    /** Every play writes the same cache file, so a second tap must not start a write while one runs or the player is open. */
    @Test
    fun aSecondPlayWaitsForTheFirstAndForThePlayerToClose() {
        val (first, second) = runBlocking { f.seed(motion(1, "PXL_1.MP.jpg"), motion(2, "PXL_2.MP.jpg")) }
        analysis.motionPhotos[first.key] = info(3_200_000)
        analysis.motionPhotos[second.key] = info(3_200_000)
        val hold = CompletableDeferred<Unit>()
        val calls = mutableListOf<String>()
        val vm = model(f.runner(), preview = { item, _ ->
            calls += item.key
            hold.await()
            File(tmp.root, "preview.mp4").apply { writeBytes(byteArrayOf(item.id.toByte())) }
        })
        until { vm.infos.value.keys.containsAll(listOf(first.key, second.key)) }
        vm.play(first)
        until { calls.size == 1 }
        vm.play(second)
        idleMain()
        assertEquals(listOf(first.key), calls)
        hold.complete(Unit)
        until { vm.playingFile.value != null }
        vm.play(second)
        idleMain()
        assertEquals(listOf(first.key), calls)
        vm.closePlayer()
        vm.play(second)
        until { calls.size == 2 }
        assertEquals(listOf(first.key, second.key), calls)
    }
}
