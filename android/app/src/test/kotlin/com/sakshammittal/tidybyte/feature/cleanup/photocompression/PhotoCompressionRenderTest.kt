package com.sakshammittal.tidybyte.feature.cleanup.photocompression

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
import com.sakshammittal.tidybyte.core.designsystem.theme.Appearance
import com.sakshammittal.tidybyte.core.designsystem.theme.TidyTheme
import com.sakshammittal.tidybyte.core.media.delete.CleanupDeleteFlow
import com.sakshammittal.tidybyte.core.platform.Formatters
import com.sakshammittal.tidybyte.core.work.compression.CompressionFixture
import com.sakshammittal.tidybyte.core.work.compression.jpegBytes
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
 * AND-36 on screen in light, dark, Arabic and 200 % font: the 2 MB list and Show All, a mark with the bar's quality
 * menu, Check Result Sizes, the confirm and a finished copy, History, and "No Large Photos". With
 * `TIDY_SCREENSHOTS=/abs/dir` it also writes PNGs.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [30], qualifiers = "w412dp-h915dp-xhdpi")
class PhotoCompressionRenderTest {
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
    private val compressor = PhotoCompressor { _, _, out ->
        hold?.await()
        out.writeBytes(jpegBytes(40))
        "image/jpeg"
    }
    private var history = 0

    @After
    fun tearDown() {
        // The scopes stop first: a session still reading the kept originals after a batch must not meet a closed database.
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

    private fun photo(id: Long, bytes: Long) = mediaItem(id, sizeBytes = bytes, dateTakenMs = 1_700_000_000_000 + id * 86_400_000)

    private val models = mutableListOf<PhotoCompressionViewModel>()

    private fun show(vararg photos: Long): PhotoCompressionViewModel {
        runBlocking { f.seed(*photos.mapIndexed { i, bytes -> photo(i + 1L, bytes) }.toTypedArray()) }
        val vm = PhotoCompressionViewModel(
            SavedStateHandle(), f.repo, CleanupDeleteFlow(f.repo, f.access, f.mutations, FakeCleanupLedger()), appScope, f.runner(),
            testPreferences(tmp.root, prefsScope), compressor, tmp.newFolder(),
        )
        models += vm
        return vm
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
        val vm = show(6_400_000, 3_100_000, 1_000_000)
        composeRule.setContent { TidyTheme(appearance) { PhotoCompressionScreen(vm, thumbnails, onBack = {}, onOpenHistory = { history++ }) } }

        // Over 2 MB only, then Show All and back.
        waitFor(plural(R.plurals.n_photos_over_n_mb_that_can_shrink, 2, 2, 2))
        save("photocompression_${name}_list")
        composeRule.onNodeWithText(string(R.string.show_all)).performClick()
        waitFor(plural(R.plurals.n_photos, 3, 3))
        composeRule.onNodeWithText(string(R.string.show_large_only)).performClick()
        waitFor(plural(R.plurals.n_photos_over_n_mb_that_can_shrink, 2, 2, 2))

        // A mark: the bar, its quality menu, the switch and Check Result Sizes.
        val first = vm.visible.value!!.first()
        composeRule.runOnIdle { vm.toggle(first) }
        waitFor(string(R.string.quality_x, string(R.string.high_quality)))
        composeRule.onNodeWithText(string(R.string.delete_originals)).assertIsDisplayed()
        composeRule.onNodeWithText(string(R.string.quality_x, string(R.string.high_quality))).performClick()
        composeRule.onNodeWithText(string(R.string.resize_to_3k_good_savings)).assertIsDisplayed()
        composeRule.onNodeWithText(string(R.string.balanced)).performClick()
        waitFor(string(R.string.quality_x, string(R.string.balanced)))
        composeRule.onNodeWithText(string(R.string.check_result_sizes)).performClick()
        composeRule.waitUntil(5_000) { vm.measured.value.isNotEmpty() }
        val measured = vm.measured.value.values.single()
        waitFor(string(R.string.x_2, Formatters.fileSize(context, measured)))
        assertInside(name, string(R.string.quality_x, string(R.string.balanced)), string(R.string.compress), string(R.string.check_result_sizes))
        save("photocompression_${name}_selected")

        // Compress asks first, then the row ends Done.
        composeRule.onNodeWithText(string(R.string.compress)).performClick()
        composeRule.onNode(isDialog()).assertIsDisplayed()
        composeRule.onNodeWithText(plural(R.plurals.compress_n_photos, 1, 1)).performClick()
        composeRule.waitUntil(10_000) { composeRule.onAllNodes(hasText(string(R.string.done))).fetchSemanticsNodes().isNotEmpty() }
        assertEquals("balanced", runBlocking { f.rows() }.single().preset)
        save("photocompression_${name}_done")

        composeRule.onNodeWithContentDescription(string(R.string.compression_history)).performClick()
        assertEquals(1, history)
    }

    @Test fun light() = render("light", Appearance.Light)

    @Test fun dark() = render("dark", Appearance.Dark)

    @Test @Config(qualifiers = "+ar") fun arabic() = render("ar", Appearance.System)

    @Test @Config(fontScale = 2f) fun largeFont() = render("font200", Appearance.Light)

    /** The screen stays on while the batch runs (as Video and Motion), and goes back to the system setting after it. */
    @Test
    fun keepsTheScreenOnDuringABatch() {
        val vm = show(6_400_000)
        lateinit var view: View
        composeRule.setContent {
            view = LocalView.current
            TidyTheme { PhotoCompressionScreen(vm, thumbnails, onBack = {}, onOpenHistory = {}) }
        }
        waitFor(Formatters.fileSize(context, 6_400_000))
        hold = CompletableDeferred()
        composeRule.runOnIdle { vm.compress(vm.visible.value!!) }
        composeRule.waitUntil(5_000) { composeRule.onRoot().fetchSemanticsNode(); view.keepScreenOn }
        hold!!.complete(Unit)
        // A semantics read lets the main thread take the batch's progress; the view flag alone does not.
        composeRule.waitUntil(10_000) { composeRule.onRoot().fetchSemanticsNode(); !view.keepScreenOn }
    }

    /** Every photo is under 2 MB: "No Large Photos", and Show All Photos lists them. */
    @Test
    fun noLargePhotosOffersShowAll() {
        val vm = show(1_000_000, 500_000)
        composeRule.setContent { TidyTheme { PhotoCompressionScreen(vm, thumbnails, onBack = {}, onOpenHistory = {}) } }
        waitFor(string(R.string.no_large_photos))
        save("photocompression_none_large")
        composeRule.onNodeWithText(string(R.string.show_all_photos)).performClick()
        waitFor(plural(R.plurals.n_photos, 2, 2))
    }
}
