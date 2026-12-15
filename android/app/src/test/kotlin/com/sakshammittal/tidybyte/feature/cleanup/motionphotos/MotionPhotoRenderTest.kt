package com.sakshammittal.tidybyte.feature.cleanup.motionphotos

import android.graphics.Bitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.lifecycle.SavedStateHandle
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sakshammittal.tidybyte.R
import com.sakshammittal.tidybyte.core.analysis.api.MotionPhotoInfo
import com.sakshammittal.tidybyte.core.data.db.CompressionMediaType
import com.sakshammittal.tidybyte.core.designsystem.theme.Appearance
import com.sakshammittal.tidybyte.core.designsystem.theme.TidyTheme
import com.sakshammittal.tidybyte.core.media.api.MediaItem
import com.sakshammittal.tidybyte.core.media.delete.CleanupDeleteFlow
import com.sakshammittal.tidybyte.core.platform.Formatters
import com.sakshammittal.tidybyte.core.work.compression.CompressionFixture
import com.sakshammittal.tidybyte.core.work.compression.Encoder
import com.sakshammittal.tidybyte.core.work.compression.EncodeResult
import com.sakshammittal.tidybyte.fakes.FakeAnalysisEngine
import com.sakshammittal.tidybyte.fakes.FakeCleanupLedger
import com.sakshammittal.tidybyte.fakes.FakeThumbnailLoader
import com.sakshammittal.tidybyte.fakes.mediaItem
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * AND-34 on screen in light, dark, Arabic and 200 % font: the list with a mark, and the estimate text. With
 * `TIDY_SCREENSHOTS=/abs/dir` it also writes PNGs.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [30], qualifiers = "w412dp-h915dp-xhdpi")
class MotionPhotoRenderTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val outDir: File? = System.getenv("TIDY_SCREENSHOTS")?.let(::File)?.also { it.mkdirs() }
    private val f = CompressionFixture()
    private val context = f.app
    private val appScope = CoroutineScope(Dispatchers.Unconfined + Job())
    private val analysis = FakeAnalysisEngine()
    private val thumbnails = FakeThumbnailLoader(thumbnail = {
        Bitmap.createBitmap(40, 30, Bitmap.Config.ARGB_8888).apply { eraseColor(0xFF5A7D8E.toInt()) }.asImageBitmap()
    })

    /** Nothing converts in these renders. */
    private val encoder = object : Encoder {
        override val mediaType = CompressionMediaType.MotionPhoto
        override fun preset(item: MediaItem) = "still"
        override suspend fun encode(original: MediaItem, out: File): EncodeResult? = null
    }

    @After
    fun tearDown() {
        f.close()
        appScope.cancel()
    }

    private fun motion(id: Long, name: String, bytes: Long) =
        mediaItem(id, name, mimeType = "image/jpeg", sizeBytes = bytes, dateTakenMs = 1_700_000_000_000 + id * 86_400_000)
            .copy(width = 4032, height = 3024)

    private fun show(
        vararg seeded: MediaItem = arrayOf(motion(1, "PXL_20260102_181502123.MP.jpg", 9_400_000), motion(2, "PXL_20251224_093011456.MP.jpg", 6_100_000)),
    ): MotionPhotoViewModel {
        val items = runBlocking { f.seed(*seeded) }
        items.forEach { analysis.motionPhotos[it.key] = MotionPhotoInfo(3_200_000, 3_200_000, null) }
        return MotionPhotoViewModel(
            SavedStateHandle(), f.repo, CleanupDeleteFlow(f.repo, f.access, f.mutations, FakeCleanupLedger()), appScope, f.runner(),
            encoder, analysis, { _, _ -> error("no preview in renders") },
        )
    }

    private fun string(id: Int, vararg args: Any) = context.getString(id, *args)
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
        composeRule.setContent { TidyTheme(appearance) { MotionPhotoScreen(vm, thumbnails, onBack = {}, onOpenHistory = {}) } }

        waitFor(string(R.string.cleanup_motion_video_size, Formatters.fileSize(context, 3_200_000)))
        assertInside(name, string(R.string.cleanup_motion_convert), string(R.string.swipe_play_motion))
        save("motionphotos_${name}_list")

        // A mark: the bar appears with its Compress action and the switch.
        val first = vm.visible.value!!.first()
        composeRule.runOnIdle { vm.toggle(first) }
        waitFor(string(R.string.cleanup_motion_convert))
        composeRule.onNodeWithText(string(R.string.delete_originals)).assertIsDisplayed()
        assertInside(name, string(R.string.platform_convert_all_live_photos), string(R.string.delete_originals))
        save("motionphotos_${name}_selected")
    }

    @Test fun light() = render("light", Appearance.Light)

    @Test fun dark() = render("dark", Appearance.Dark)

    @Test @Config(qualifiers = "+ar") fun arabic() = render("ar", Appearance.System)

    @Test @Config(fontScale = 2f) fun largeFont() = render("font200", Appearance.Light)

    @Test fun anUnknownSizeReadsSizeUnknown() {
        // MediaStore reports no SIZE (SAFE-19): the row says so instead of "0 B".
        val vm = show(motion(1, "PXL_20260102_181502123.MP.jpg", 0))
        composeRule.setContent { TidyTheme(Appearance.Light) { MotionPhotoScreen(vm, thumbnails, onBack = {}, onOpenHistory = {}) } }
        waitFor(string(R.string.size_unknown))
        composeRule.onNodeWithText("0 B").assertDoesNotExist()
    }
}
