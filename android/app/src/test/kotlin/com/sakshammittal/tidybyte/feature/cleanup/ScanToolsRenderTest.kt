package com.sakshammittal.tidybyte.feature.cleanup

import android.graphics.Bitmap
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sakshammittal.tidybyte.R
import com.sakshammittal.tidybyte.core.analysis.image.Exposure
import com.sakshammittal.tidybyte.core.analysis.image.ImageQuality
import com.sakshammittal.tidybyte.core.data.prefs.PrefKeys
import com.sakshammittal.tidybyte.core.designsystem.theme.Appearance
import com.sakshammittal.tidybyte.core.designsystem.theme.TidyTheme
import com.sakshammittal.tidybyte.core.media.api.AccessState
import com.sakshammittal.tidybyte.core.media.api.BlurSensitivity
import com.sakshammittal.tidybyte.core.media.api.MediaAccess
import com.sakshammittal.tidybyte.core.media.delete.CleanupDeleteFlow
import com.sakshammittal.tidybyte.core.platform.Formatters
import com.sakshammittal.tidybyte.fakes.FakeAccessRepository
import com.sakshammittal.tidybyte.fakes.FakeCleanupLedger
import com.sakshammittal.tidybyte.fakes.FakeMediaMutations
import com.sakshammittal.tidybyte.fakes.FakeMediaRepository
import com.sakshammittal.tidybyte.fakes.FakeScanRepository
import com.sakshammittal.tidybyte.fakes.FakeThumbnailLoader
import com.sakshammittal.tidybyte.fakes.mediaItem
import com.sakshammittal.tidybyte.fakes.testPreferences
import com.sakshammittal.tidybyte.feature.cleanup.blurry.BlurryScanner
import com.sakshammittal.tidybyte.feature.cleanup.blurry.BlurryScreen
import com.sakshammittal.tidybyte.feature.cleanup.blurry.BlurryViewModel
import com.sakshammittal.tidybyte.feature.cleanup.similar.PhotoQuality
import com.sakshammittal.tidybyte.feature.cleanup.similar.SimilarAnalysis
import com.sakshammittal.tidybyte.feature.cleanup.similar.SimilarScanner
import com.sakshammittal.tidybyte.feature.cleanup.similar.SimilarScreen
import com.sakshammittal.tidybyte.feature.cleanup.similar.SimilarViewModel
import java.io.File
import java.text.NumberFormat
import java.util.Locale
import kotlin.math.abs
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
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
 * AND-24 and AND-25 on screen: each state of Similar Photos and Blurry Photos (idle with its setting, scanning, error,
 * empty, results, compare or an empty tab, the rescan offer, partial access, New Scan) in light, dark, Arabic and
 * 200 % font, with a click on each control. With `TIDY_SCREENSHOTS=/abs/dir` it also writes PNGs for a visual check.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [30], qualifiers = "w412dp-h915dp-xhdpi")
class ScanToolsRenderTest {
    @get:Rule
    val composeRule = createComposeRule()

    @get:Rule
    val tmp = TemporaryFolder()

    private val outDir: File? = System.getenv("TIDY_SCREENSHOTS")?.let(::File)?.also { it.mkdirs() }
    private val context = ApplicationProvider.getApplicationContext<android.content.Context>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val prefsScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val preferences by lazy { testPreferences(tmp.root, prefsScope) }
    private var now = 0L
    private val scans = FakeScanRepository(scope) { ++now }
    private val access = FakeAccessRepository()
    private val media = FakeMediaRepository()
    private val flow = CleanupDeleteFlow(media, access, FakeMediaMutations(), FakeCleanupLedger())
    private val colors = listOf(0xFF6B8E5A, 0xFF3E6B8A, 0xFFB07A4F).map { it.toInt() }
    private val thumbnails = FakeThumbnailLoader(thumbnail = { item ->
        Bitmap.createBitmap(40, 30, Bitmap.Config.ARGB_8888).apply { eraseColor(colors[(item.id % 3).toInt()]) }.asImageBitmap()
    })

    /** What the scan lambdas do: wait on [hold], fail, or find what the maps say. */
    private var hold: CompletableDeferred<Unit>? = null
    private var fail = false

    private suspend fun step() {
        hold?.await()
        if (fail) error("Disk read failed")
    }

    @After
    fun tearDown() {
        scope.cancel()
        prefsScope.cancel()
    }

    private fun string(id: Int) = context.getString(id)
    private fun text(id: Int) = composeRule.onNodeWithText(string(id))
    private fun waitFor(value: String) = composeRule.waitUntil(5_000) { composeRule.onAllNodes(hasText(value, substring = true)).fetchSemanticsNodes().isNotEmpty() }

    private fun save(name: String, node: SemanticsNodeInteraction = composeRule.onRoot()) {
        val dir = outDir ?: return
        composeRule.waitForIdle()
        val bitmap = node.captureToImage().asAndroidBitmap()
        File(dir, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun assertCentered(name: String, label: Int) {
        val root = composeRule.onRoot().fetchSemanticsNode().boundsInRoot
        val node = text(label).fetchSemanticsNode().boundsInRoot
        // 2 px = the node 1 px off center: each nested centering rounds half a pixel.
        assertTrue("$name ${string(label)} gutters ${node.left} / ${root.right - node.right}", abs(node.left - (root.right - node.right)) <= 2f)
    }

    private fun assertInside(name: String, vararg labels: String) {
        val root = composeRule.onRoot().fetchSemanticsNode().boundsInRoot
        labels.forEach { label ->
            composeRule.onAllNodesWithText(label, substring = true).fetchSemanticsNodes().forEach {
                assertTrue("$name '$label' ${it.boundsInRoot} inside $root", it.boundsInRoot.left >= 0f && it.boundsInRoot.right <= root.right)
            }
        }
    }

    /** Scanning (Cancel), error (Try Again), empty (Scan Again), then results from [found], marked by [ready]. */
    private fun scanThroughStates(name: String, found: () -> Unit, empty: () -> Unit, ready: String) {
        hold = CompletableDeferred()
        text(R.string.start_scan).performClick()
        waitFor(string(R.string.scanning))
        text(R.string.cancel).assertIsDisplayed()
        save("${name}_scanning")
        fail = true
        hold!!.complete(Unit)
        waitFor(string(R.string.something_went_wrong))
        composeRule.onNodeWithText("Disk read failed").assertIsDisplayed()
        save("${name}_error")
        fail = false
        empty()
        text(R.string.try_again).performClick()
        waitFor(string(R.string.cleanup_nothing_found))
        save("${name}_empty")
        found()
        text(R.string.scan_again).performClick()
        waitFor(ready)
    }

    /** The slider's semantics action: the value, then the end of the drag. */
    private fun slide(to: Float) =
        composeRule.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.SetProgress)).performSemanticsAction(SemanticsActions.SetProgress) { it(to) }

    // Similar: a near pair 1-2 (2 is blurry, so 1 keeps) and a run 3-5 (4 is a favorite and keeps).

    private val similarItems = listOf(0L, 1, 100, 101, 102).mapIndexed { index, seconds ->
        mediaItem(index + 1L, dateTakenMs = seconds * 1_000, isFavorite = index == 3)
    }

    /** All the same picture, or each its own (no groups). */
    private var alike = true

    private fun renderSimilar(name: String, appearance: Appearance) {
        media.library = similarItems
        val scanner = SimilarScanner { item ->
            step()
            val vector = if (alike) floatArrayOf(1f, 0f) else FloatArray(8) { if (it == item.id.toInt()) 1f else 0f }
            SimilarAnalysis(vector, PhotoQuality(if (item.id == 2L) 30f else 300f, 0.5f))
        }
        val vm = SimilarViewModel(SavedStateHandle(), scans, media, access, flow, scope, preferences, scanner)
        var partial by mutableStateOf(false)
        composeRule.setContent { TidyTheme(appearance) { SimilarScreen(vm, scans, thumbnails, onBack = {}, partialAccess = partial) } }

        // Idle: the window slider moves the explainer and saves the setting.
        text(R.string.start_scan).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.time_window_n_s, 5)).assertIsDisplayed()
        save("similar_${name}_idle")
        assertCentered(name, R.string.start_scan)
        slide(10f)
        composeRule.onNodeWithText(context.getString(R.string.groups_photos_taken_within_n_seconds_of_each_other, 10)).assertIsDisplayed()

        scanThroughStates(
            "similar_$name",
            found = { alike = true },
            empty = { alike = false },
            ready = context.resources.getQuantityString(R.plurals.n_group_found, 2, 2),
        )
        val sharpest = context.getString(R.string.recommended_to_keep_x, string(R.string.sharpest))
        composeRule.onNodeWithText(sharpest).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.recommended_to_keep_x, string(R.string.favorite))).assertIsDisplayed()
        text(R.string.nothing_is_selected_tap_the_circles_to_pick_or_tap_select_al).assertIsDisplayed()
        assertInside(name, string(R.string.compare), string(R.string.select), string(R.string.select_all), string(R.string.new_scan))
        save("similar_${name}_results")
        // Select All marks the suggestion: 2, 3 and 5 (1 and the favorite 4 keep).
        text(R.string.select_all).performClick()
        text(R.string.deselect_all).assertIsDisplayed()
        composeRule.runOnIdle { assertEquals(3, vm.selected.size) }
        text(R.string.deselect_all).performClick()
        composeRule.runOnIdle { assertTrue(vm.selected.isEmpty()) }
        // Compare opens the pager with the measured bars; back closes it.
        composeRule.onAllNodesWithText(string(R.string.compare)).onFirst().performClick()
        composeRule.onNodeWithText(context.getString(R.string.n_of_n, 1, 2)).assertIsDisplayed()
        composeRule.onAllNodesWithText(string(R.string.sharpness)).onFirst().assertIsDisplayed()
        save("similar_${name}_compare")
        composeRule.onNodeWithContentDescription(string(R.string.designsystem_back)).performClick()
        text(R.string.new_scan).assertIsDisplayed()
        access.current.value = AccessState(MediaAccess.Partial, canManageMedia = false, canNotify = false)
        partial = true
        waitFor(string(R.string.limited_photo_access))
        save("similar_${name}_partial")
        // New Scan shows the slider again, at the saved window.
        text(R.string.new_scan).performClick()
        text(R.string.start_scan).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.time_window_n_s, 10)).assertIsDisplayed()
    }

    @Test fun similarLight() = renderSimilar("light", Appearance.Light)

    @Test fun similarDark() = renderSimilar("dark", Appearance.Dark)

    @Test @Config(qualifiers = "+ar") fun similarArabic() = renderSimilar("ar", Appearance.System)

    @Test @Config(fontScale = 2f) fun similarLargeFont() = renderSimilar("font200", Appearance.Light)

    // Blurry: 1 blurry, 2 dark, 3 blurry and dark, 4 sharp, 5 a screenshot, 6 unreadable. Nothing is bright.

    private val blurryItems = (1L..6).map { id ->
        if (id == 5L) mediaItem(id, relativePath = "Pictures/Screenshots/") else mediaItem(id)
    }

    /** Variance and luma by id; 6 never decodes. */
    private var measures = mapOf(1L to (10f to 0.5f), 2L to (300f to 0.05f), 3L to (10f to 0.05f), 4L to (300f to 0.5f), 5L to (10f to 0.5f))

    private fun renderBlurry(name: String, appearance: Appearance) {
        media.library = blurryItems
        val scanner = BlurryScanner { item, sensitivity ->
            step()
            measures[item.id]?.let { (variance, luma) -> ImageQuality(variance, Exposure(luma, 0f, 0f), sensitivity) }
        }
        val vm = BlurryViewModel(SavedStateHandle(), scans, media, access, flow, scope, preferences, scanner)
        var partial by mutableStateOf(false)
        val reviewed = mutableListOf<List<String>>()
        composeRule.setContent {
            TidyTheme(appearance) { BlurryScreen(vm, scans, thumbnails, onBack = {}, onReviewInSwipe = { reviewed += it }, partialAccess = partial) }
        }

        text(R.string.start_scan).assertIsDisplayed()
        text(R.string.blur_detection_sensitivity).assertIsDisplayed()
        text(R.string.medium).assertIsDisplayed()
        save("blurry_${name}_idle")
        assertCentered(name, R.string.start_scan)

        val sharp = measures
        scanThroughStates(
            "blurry_$name",
            found = { measures = sharp },
            empty = { measures = sharp.mapValues { 300f to 0.5f } },
            ready = context.getString(R.string.blurry_n, 2),
        )
        composeRule.onNodeWithText(context.getString(R.string.dark_n, 2)).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.bright_n, 0)).assertIsDisplayed()
        composeRule.onNodeWithText(context.resources.getQuantityString(R.plurals.n_screenshots_skipped_covered_by_the_screenshots_tool, 1, 1)).assertIsDisplayed()
        composeRule.onNodeWithText(context.resources.getQuantityString(R.plurals.cleanup_n_skipped, 1, 1)).assertIsDisplayed()
        assertInside(name, string(R.string.select_all), string(R.string.new_scan), string(R.string.review_with_swipe))
        save("blurry_${name}_results")
        // Select All marks the open tab; the delete bar counts them.
        text(R.string.select_all).performClick()
        val deleteTwo = context.resources.getQuantityString(R.plurals.designsystem_delete_n_size, 2, 2, Formatters.fileSize(context, 2_000_000))
        composeRule.onNodeWithText(deleteTwo).assertIsDisplayed()
        text(R.string.deselect_all).performClick()
        // Review with Swipe hands off the open tab.
        text(R.string.review_with_swipe).performClick()
        composeRule.runOnIdle { assertEquals(listOf(listOf(mediaItem(3).key, mediaItem(1).key)), reviewed) }
        // The Dark tab, then the empty Bright tab.
        composeRule.onNodeWithText(context.getString(R.string.dark_n, 2)).performClick()
        composeRule.runOnIdle { assertEquals(listOf(3L, 2L), vm.visible.value!!.map { it.id }) }
        composeRule.onNodeWithText(context.getString(R.string.bright_n, 0)).performClick()
        text(R.string.all_clear).assertIsDisplayed()
        text(R.string.no_issues_found_in_this_category).assertIsDisplayed()
        save("blurry_${name}_empty_tab")
        // A new setting offers a rescan.
        runBlocking { preferences.set(PrefKeys.blurSensitivity, BlurSensitivity.High.name) }
        val offer = context.getString(R.string.cleanup_sensitivity_changed, string(R.string.medium), string(R.string.high))
        waitFor(offer)
        save("blurry_${name}_rescan_offer")
        partial = true
        waitFor(string(R.string.limited_photo_access))
        save("blurry_${name}_partial")
        // New Scan shows the picker at the new setting; a tap saves Low.
        text(R.string.new_scan).performClick()
        text(R.string.start_scan).assertIsDisplayed()
        text(R.string.low).performClick()
        composeRule.waitUntil(5_000) { vm.sensitivity.value == BlurSensitivity.Low }
    }

    @Test fun blurryLight() = renderBlurry("light", Appearance.Light)

    @Test fun blurryDark() = renderBlurry("dark", Appearance.Dark)

    @Test @Config(qualifiers = "+ar") fun blurryArabic() = renderBlurry("ar", Appearance.System)

    @Test @Config(fontScale = 2f) fun blurryLargeFont() = renderBlurry("font200", Appearance.Light)

    /** The marks are shared, but the delete bar counts only the open tab's marks: Delete never sends a photo out of view. */
    @Test
    fun blurryDeleteBarCountsTheOpenTabOnly() {
        media.library = blurryItems
        val scanner = BlurryScanner { item, sensitivity ->
            measures[item.id]?.let { (variance, luma) -> ImageQuality(variance, Exposure(luma, 0f, 0f), sensitivity) }
        }
        val vm = BlurryViewModel(SavedStateHandle(), scans, media, access, flow, scope, preferences, scanner)
        composeRule.setContent { TidyTheme(Appearance.Light) { BlurryScreen(vm, scans, thumbnails, onBack = {}, onReviewInSwipe = {}) } }
        text(R.string.start_scan).performClick()
        waitFor(context.getString(R.string.blurry_n, 2))
        fun deleteBar(count: Int) =
            context.resources.getQuantityString(R.plurals.designsystem_delete_n_size, count, count, Formatters.fileSize(context, count * 1_000_000L))
        // Blurry is 1 and 3. Dark is 2 and 3: of the marks 1 and 3, only 3 is on it.
        text(R.string.select_all).performClick()
        composeRule.onNodeWithText(deleteBar(2)).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.dark_n, 2)).performClick()
        composeRule.onNodeWithText(deleteBar(1)).assertIsDisplayed()
        // Select All on Dark adds 2: three marks, two of them on this tab.
        text(R.string.select_all).performClick()
        composeRule.runOnIdle { assertEquals(3, vm.selection.value.keys.size) }
        composeRule.onNodeWithText(deleteBar(2)).assertIsDisplayed()
    }

    /** Each tile's score bar reads its tab's label and the percentage. */
    @Test
    fun blurryScoreBarsReadTheirLabel() {
        media.library = blurryItems
        val scanner = BlurryScanner { item, sensitivity ->
            measures[item.id]?.let { (variance, luma) -> ImageQuality(variance, Exposure(luma, 0f, 0f), sensitivity) }
        }
        val vm = BlurryViewModel(SavedStateHandle(), scans, media, access, flow, scope, preferences, scanner)
        composeRule.setContent { TidyTheme(Appearance.Light) { BlurryScreen(vm, scans, thumbnails, onBack = {}, onReviewInSwipe = {}) } }
        text(R.string.start_scan).performClick()
        waitFor(context.getString(R.string.blurry_n, 2))
        // Variance 10: 1 - 10/300 = 97 %.
        val percent = NumberFormat.getPercentInstance(Locale.US).format((1 - 10f / 300f).toDouble())
        val bars = composeRule.onAllNodesWithContentDescription("${string(R.string.blur)} $percent", useUnmergedTree = true)
        assertEquals(2, bars.fetchSemanticsNodes().size)
    }
}
