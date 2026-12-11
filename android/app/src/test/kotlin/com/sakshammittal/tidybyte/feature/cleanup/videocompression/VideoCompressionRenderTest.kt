package com.sakshammittal.tidybyte.feature.cleanup.videocompression

import android.graphics.Bitmap
import android.view.View
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sakshammittal.tidybyte.R
import com.sakshammittal.tidybyte.core.data.db.CompressionMediaType
import com.sakshammittal.tidybyte.core.data.db.CompressionOutcome
import com.sakshammittal.tidybyte.core.data.db.CompressionRecord
import com.sakshammittal.tidybyte.core.designsystem.theme.Appearance
import com.sakshammittal.tidybyte.core.designsystem.theme.TidyTheme
import com.sakshammittal.tidybyte.core.media.delete.CleanupDeleteFlow
import com.sakshammittal.tidybyte.core.platform.Formatters
import com.sakshammittal.tidybyte.core.work.compression.CompressionFixture
import com.sakshammittal.tidybyte.core.work.compression.EncodeResult
import com.sakshammittal.tidybyte.core.work.compression.MotionPhotoEncoder
import com.sakshammittal.tidybyte.fakes.FakeCleanupLedger
import com.sakshammittal.tidybyte.fakes.FakeThumbnailLoader
import com.sakshammittal.tidybyte.fakes.mediaItem
import com.sakshammittal.tidybyte.fakes.testPreferences
import com.sakshammittal.tidybyte.feature.cleanup.common.idleMain
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * AND-35 on screen in light, dark, Arabic and 200 % font: the video list, a mark with the bar's preset menu, the
 * confirm and a finished copy, History, the screen kept on during a batch, and the history screen. With
 * `TIDY_SCREENSHOTS=/abs/dir` it also writes PNGs.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [30], qualifiers = "w412dp-h915dp-xhdpi")
class VideoCompressionRenderTest {
    @get:Rule
    val composeRule = createComposeRule()

    @get:Rule
    val tmp = TemporaryFolder()

    private val outDir: File? = System.getenv("TIDY_SCREENSHOTS")?.let(::File)?.also { it.mkdirs() }
    private val f = CompressionFixture()
    private val context = f.app
    private val prefsScope = CoroutineScope(Dispatchers.IO + Job())
    private val appScope = CoroutineScope(Dispatchers.Unconfined + Job())
    private val thumbnails = FakeThumbnailLoader(thumbnail = {
        Bitmap.createBitmap(40, 30, Bitmap.Config.ARGB_8888).apply { eraseColor(0xFF5A7D8E.toInt()) }.asImageBitmap()
    })
    private var hold: CompletableDeferred<Unit>? = null
    private var failing = emptySet<String>()
    private val transcoder = VideoTranscoder { original, _, out ->
        hold?.await()
        if (original.key in failing) throw java.io.IOException("encoder died")
        out.writeBytes(ByteArray(1_000))
        EncodeResult("video/mp4")
    }
    private var history = 0

    @After
    fun tearDown() {
        // The scopes stop first: a batch that is still committing, or a session still reading the kept originals
        // after it, must not meet a closed database.
        models.forEach { it.viewModelScope.cancel() }
        val end = System.currentTimeMillis() + 5_000
        while (models.any { !it.viewModelScope.coroutineContext.job.isCompleted } && System.currentTimeMillis() < end) {
            idleMain()
            Thread.sleep(5)
        }
        appScope.cancel()
        prefsScope.cancel()
        f.close()
    }

    private fun video(id: Long, bytes: Long, width: Int, height: Int) =
        mediaItem(id, "VID_$id.mp4", mimeType = "video/mp4", sizeBytes = bytes, dateTakenMs = 1_700_000_000_000 + id * 86_400_000)
            .copy(width = width, height = height, durationMs = 95_000)

    private val models = mutableListOf<VideoCompressionViewModel>()

    private fun show(): VideoCompressionViewModel {
        runBlocking { f.seed(video(1, 412_000_000, 3840, 2160), video(2, 96_500_000, 1920, 1080), video(3, 24_800_000, 1280, 720)) }
        return VideoCompressionViewModel(
            SavedStateHandle(), f.repo, CleanupDeleteFlow(f.repo, f.access, f.mutations, FakeCleanupLedger()), appScope, f.runner(),
            testPreferences(tmp.root, prefsScope), transcoder, MutableStateFlow(null),
        ).also(models::add)
    }

    private fun string(id: Int, vararg args: Any) = context.getString(id, *args)
    private fun plural(id: Int, n: Int, vararg args: Any) = context.resources.getQuantityString(id, n, *args)
    private fun waitFor(value: String) = composeRule.waitUntil(5_000) { composeRule.onAllNodes(hasText(value)).fetchSemanticsNodes().isNotEmpty() }

    private fun save(name: String) {
        val dir = outDir ?: return
        composeRule.waitForIdle()
        val bitmap = composeRule.onRoot().captureToImage().asAndroidBitmap()
        File(dir, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun assertInside(name: String, vararg labels: String) {
        val root = composeRule.onRoot().fetchSemanticsNode().boundsInRoot
        labels.forEach { label ->
            composeRule.onAllNodesWithText(label).fetchSemanticsNodes().forEach {
                assertTrue("$name '$label' ${it.boundsInRoot} inside $root", it.boundsInRoot.left >= 0f && it.boundsInRoot.right <= root.right)
            }
        }
    }

    private fun render(name: String, appearance: Appearance) {
        val vm = show()
        composeRule.setContent { TidyTheme(appearance) { VideoCompressionScreen(vm, thumbnails, onBack = {}, onOpenHistory = { history++ }) } }

        waitFor(Formatters.fileSize(context, 412_000_000))
        waitFor(string(R.string.cleanup_dimensions, 3840, 2160))
        save("videocompression_${name}_list")

        // A mark: the bar, its preset menu with the descriptions, and the switch.
        val first = vm.visible.value!!.first()
        composeRule.runOnIdle { vm.toggle(first) }
        val p1080 = string(R.string.cleanup_preset_1080p)
        val p720 = string(R.string.cleanup_preset_720p)
        waitFor(string(R.string.quality_x, p1080))
        composeRule.onNodeWithText(string(R.string.delete_originals)).assertIsDisplayed()
        composeRule.onNodeWithText(string(R.string.quality_x, p1080)).performClick()
        composeRule.onNodeWithText(string(R.string.decent_quality_major_savings)).assertIsDisplayed()
        composeRule.onNodeWithText(p720).performClick()
        waitFor(string(R.string.quality_x, p720))
        assertInside(name, string(R.string.quality_x, p720), string(R.string.compress))
        save("videocompression_${name}_selected")

        // Compress asks first, then the row ends Done.
        composeRule.onNodeWithText(string(R.string.compress)).performClick()
        composeRule.onNode(isDialog()).assertIsDisplayed()
        composeRule.onNodeWithText(plural(R.plurals.compress_n_videos, 1, 1)).performClick()
        composeRule.waitUntil(10_000) { composeRule.onAllNodes(hasText(string(R.string.done))).fetchSemanticsNodes().isNotEmpty() }
        assertEquals("720p", runBlocking { f.rows() }.single().preset)
        save("videocompression_${name}_done")

        composeRule.onNodeWithContentDescription(string(R.string.compression_history)).performClick()
        assertEquals(1, history)
    }

    @Test fun light() = render("light", Appearance.Light)

    @Test fun dark() = render("dark", Appearance.Dark)

    @Test @Config(qualifiers = "+ar") fun arabic() = render("ar", Appearance.System)

    @Test @Config(fontScale = 2f) fun largeFont() = render("font200", Appearance.Light)

    /** The screen stays on while the batch runs, and goes back to the system setting after it. */
    @Test
    fun keepsTheScreenOnDuringABatch() {
        val vm = show()
        lateinit var view: View
        composeRule.setContent {
            view = LocalView.current
            TidyTheme { VideoCompressionScreen(vm, thumbnails, onBack = {}, onOpenHistory = {}) }
        }
        waitFor(Formatters.fileSize(context, 412_000_000))
        hold = CompletableDeferred()
        composeRule.runOnIdle { vm.compress(vm.visible.value!!.take(1)) }
        composeRule.waitUntil(5_000) { composeRule.onRoot().fetchSemanticsNode(); view.keepScreenOn }
        save("videocompression_running")
        hold!!.complete(Unit)
        // A semantics read lets the main thread take the batch's progress; the view flag alone does not.
        composeRule.waitUntil(10_000) { composeRule.onRoot().fetchSemanticsNode(); !view.keepScreenOn }
    }

    /** A batch with a failure and a declined trash: the failure summary first, then the kept originals, never both. */
    @Test
    fun oneDialogAtATime() {
        val vm = show()
        composeRule.setContent { TidyTheme { VideoCompressionScreen(vm, thumbnails, onBack = {}, onOpenHistory = {}) } }
        waitFor(Formatters.fileSize(context, 412_000_000))
        val (saved, broken) = vm.visible.value!!
        failing = setOf(broken.key)
        f.mutations.declined = true
        composeRule.runOnIdle { vm.compress(listOf(saved, broken)) }
        waitFor(string(R.string.compressed_n_of_n_n_failed, 1, 2, 1))
        assertEquals(1, composeRule.onAllNodes(isDialog()).fetchSemanticsNodes().size)

        composeRule.onNodeWithText(string(R.string.ok)).performClick()
        waitFor(plural(R.plurals.cleanup_n_originals_kept, 1, 1))
        assertEquals(1, composeRule.onAllNodes(isDialog()).fetchSemanticsNodes().size)
    }

    private val records = listOf(
        CompressionRecord(1, "external_primary:1", "external_primary:9", CompressionMediaType.Video, 412_000_000, 96_000_000, "720p", CompressionOutcome.Completed, true, true, 1_733_000_000_000),
        CompressionRecord(2, "external_primary:2", "external_primary:8", CompressionMediaType.Photo, 6_400_000, 1_900_000, "balanced", CompressionOutcome.Kept, true, false, 1_732_000_000_000),
        CompressionRecord(3, "external_primary:3", null, CompressionMediaType.Photo, 2_100_000, 0, "max-1000000", CompressionOutcome.Skipped, false, true, 1_731_000_000_000),
        CompressionRecord(4, "external_primary:4", null, CompressionMediaType.Video, 88_000_000, 0, "1080p", CompressionOutcome.Failed, true, true, 1_730_000_000_000),
    )

    private fun top(text: String) = composeRule.onAllNodesWithText(text).fetchSemanticsNodes().first().boundsInRoot.top

    private fun renderHistory(name: String, appearance: Appearance) {
        composeRule.setContent { TidyTheme(appearance) { CompressionHistoryScreen(flowOf(records), onBack = {}) } }
        waitFor(plural(R.plurals.n_compressions, 1, 1))
        waitFor(string(R.string.total_saved_x, Formatters.fileSize(context, 316_000_000)))
        listOf(string(R.string.failed), string(R.string.kept), string(R.string.no_savings), string(R.string.balanced), string(R.string.cleanup_preset_720p))
            .forEach { composeRule.onNodeWithText(it).assertIsDisplayed() }
        assertInside(name, string(R.string.saved_x, Formatters.fileSize(context, 316_000_000)), string(R.string.failed))
        save("compressionhistory_$name")

        // Newest first, then Largest: the 412 MB row stays on top, the 88 MB video moves over the 6.4 MB photo.
        val big = Formatters.fileSize(context, 88_000_000)
        val photo = Formatters.fileSize(context, 6_400_000)
        assertTrue(top(photo) < top(big))
        composeRule.onNodeWithText(string(R.string.sort)).performClick()
        composeRule.onNodeWithText(string(R.string.largest)).performClick()
        composeRule.waitUntil(5_000) { top(big) < top(photo) }
    }

    @Test fun historyLight() = renderHistory("light", Appearance.Light)

    @Test fun historyDark() = renderHistory("dark", Appearance.Dark)

    @Test @Config(qualifiers = "+ar") fun historyArabic() = renderHistory("ar", Appearance.System)

    @Test @Config(fontScale = 2f) fun historyLargeFont() = renderHistory("font200", Appearance.Light)

    /** A converted Motion Photo stores the preset id "still": the row names it, never the raw id. */
    @Test
    fun aMotionPhotoRowShowsStillImage() {
        val motion = CompressionRecord(
            5, "external_primary:5", "external_primary:7", CompressionMediaType.MotionPhoto, 4_000_000, 1_000_000,
            MotionPhotoEncoder.PRESET_STILL, CompressionOutcome.Kept, true, false, 1_733_000_000_000,
        )
        composeRule.setContent { TidyTheme { CompressionHistoryScreen(flowOf(listOf(motion)), onBack = {}) } }
        waitFor(string(R.string.still_image))
        assertTrue(composeRule.onAllNodesWithText(MotionPhotoEncoder.PRESET_STILL).fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun emptyHistory() {
        composeRule.setContent { TidyTheme { CompressionHistoryScreen(flowOf(emptyList()), onBack = {}) } }
        waitFor(string(R.string.no_history))
        composeRule.onNodeWithText(string(R.string.compressed_photos_and_videos_will_appear_here)).assertIsDisplayed()
        save("compressionhistory_empty")
    }
}
