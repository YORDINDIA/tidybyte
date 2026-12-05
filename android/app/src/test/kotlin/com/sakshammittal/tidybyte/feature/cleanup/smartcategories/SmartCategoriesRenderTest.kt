package com.sakshammittal.tidybyte.feature.cleanup.smartcategories

import android.graphics.Bitmap
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sakshammittal.tidybyte.R
import com.sakshammittal.tidybyte.core.analysis.ml.ContentSignals
import com.sakshammittal.tidybyte.core.data.prefs.PrefKeys
import com.sakshammittal.tidybyte.core.designsystem.theme.Appearance
import com.sakshammittal.tidybyte.core.designsystem.theme.TidyTheme
import com.sakshammittal.tidybyte.core.media.api.CategorySensitivity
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
import java.io.File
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
 * AND-31 on screen: each state of Smart Categories (idle, scanning, error, empty, results, a chip, a search, an
 * unsupported search, the rescan offer, the Saved from Apps note, partial access) in light, dark, Arabic and 200 % font,
 * with a click on each control. With `TIDY_SCREENSHOTS=/abs/dir` it also writes PNGs for a visual check.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [30], qualifiers = "w412dp-h915dp-xhdpi")
class SmartCategoriesRenderTest {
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

    /** 1 a dog (Pets); 2 a document; 3 a chat photo of a dog (Saved from Apps, Pets); 4 unreadable (skipped). */
    private val library = listOf(
        mediaItem(1),
        mediaItem(2),
        mediaItem(3, displayName = "IMG-20260101-WA0003.jpg", relativePath = "Pictures/WhatsApp/"),
        mediaItem(4),
    )
    private val signals = mapOf(
        1L to ContentSignals(mapOf("dog" to 0.9f), 0f, 0f),
        2L to ContentSignals(emptyMap(), 0.5f, 0f),
        3L to ContentSignals(mapOf("dog" to 0.8f), 0f, 0f),
    )

    /** What the scan does: wait on [hold], fail, or read [signals]. */
    private var hold: CompletableDeferred<Unit>? = null
    private var fail = false
    private val scanner = SmartCategoriesScanner { item, _ ->
        hold?.await()
        if (fail) error("Disk read failed")
        signals[item.id]
    }

    @After
    fun tearDown() {
        scope.cancel()
        prefsScope.cancel()
    }

    private fun string(id: Int) = context.getString(id)
    private fun text(id: Int) = composeRule.onNodeWithText(string(id))
    private fun chip(label: Int, count: Int) = context.getString(R.string.x_n, string(label), count)
    private fun waitFor(value: String) = composeRule.waitUntil(5_000) { composeRule.onAllNodes(hasText(value, substring = true)).fetchSemanticsNodes().isNotEmpty() }
    private fun waitForNo(value: String) = composeRule.waitUntil(5_000) { composeRule.onAllNodes(hasText(value, substring = true)).fetchSemanticsNodes().isEmpty() }
    private fun deleteBar(count: Int) =
        context.resources.getQuantityString(R.plurals.designsystem_delete_n_size, count, count, Formatters.fileSize(context, count * 1_000_000L))

    private fun save(name: String, node: SemanticsNodeInteraction = composeRule.onRoot()) {
        val dir = outDir ?: return
        composeRule.waitForIdle()
        val bitmap = node.captureToImage().asAndroidBitmap()
        File(dir, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun assertInside(name: String, vararg labels: String) {
        val root = composeRule.onRoot().fetchSemanticsNode().boundsInRoot
        labels.forEach { label ->
            composeRule.onAllNodes(hasText(label, substring = true)).fetchSemanticsNodes().forEach {
                assertTrue("$name '$label' ${it.boundsInRoot} inside $root", it.boundsInRoot.left >= 0f && it.boundsInRoot.right <= root.right)
            }
        }
    }

    private fun searchFor(value: String) {
        val field = composeRule.onNode(hasSetTextAction())
        field.performTextClearance()
        field.performTextInput(value)
    }

    private fun render(name: String, appearance: Appearance) {
        media.library = library
        val vm = SmartCategoriesViewModel(SavedStateHandle(), scans, media, access, flow, scope, preferences, scanner)
        var partial by mutableStateOf(false)
        val reviewed = mutableListOf<Pair<List<String>, String?>>()
        composeRule.setContent {
            TidyTheme(appearance) {
                SmartCategoriesScreen(vm, scans, thumbnails, onBack = {}, onReviewInSwipe = { keys, deck -> reviewed += keys to deck }, partialAccess = partial)
            }
        }

        // Idle: the explainer and a centered Start Scan.
        text(R.string.group_photos_into_memes_documents_food_pets_nature_selfies_a).assertIsDisplayed()
        val root = composeRule.onRoot().fetchSemanticsNode().boundsInRoot
        val start = text(R.string.start_scan).fetchSemanticsNode().boundsInRoot
        assertTrue("$name Start Scan gutters", abs(start.left - (root.right - start.right)) <= 2f)
        save("smart_${name}_idle")

        // Scanning (Cancel), error (Try Again), empty (Scan Again), then the results.
        hold = CompletableDeferred()
        text(R.string.start_scan).performClick()
        waitFor(string(R.string.scanning))
        text(R.string.cancel).assertIsDisplayed()
        save("smart_${name}_scanning")
        fail = true
        hold!!.complete(Unit)
        waitFor(string(R.string.something_went_wrong))
        composeRule.onNodeWithText("Disk read failed").assertIsDisplayed()
        fail = false
        media.library = emptyList()
        text(R.string.try_again).performClick()
        waitFor(string(R.string.cleanup_nothing_found))
        text(R.string.we_couldn_t_sort_any_photos_into_categories).assertIsDisplayed()
        save("smart_${name}_empty")
        media.library = library
        text(R.string.scan_again).performClick()

        // Results: the chips in iOS order, the first one open, the skipped photo counted.
        waitFor(chip(R.string.documents, 1))
        composeRule.onNodeWithText(chip(R.string.pets, 2)).assertIsDisplayed()
        composeRule.onNodeWithText(chip(R.string.saved_from_apps, 1)).assertExists()
        composeRule.onNodeWithText(context.resources.getQuantityString(R.plurals.cleanup_n_skipped, 1, 1)).assertIsDisplayed()
        composeRule.runOnIdle { assertEquals(listOf(2L), vm.visible.value!!.map { it.id }) }
        assertInside(name, string(R.string.search_scanned_photos), string(R.string.select_all), string(R.string.scan_again), string(R.string.review_with_swipe))
        save("smart_${name}_results")

        // A chip opens its category; Select All marks it; Review with Swipe sends it with its deck key.
        composeRule.onNodeWithText(chip(R.string.pets, 2)).performClick()
        composeRule.runOnIdle { assertEquals(listOf(3L, 1L), vm.visible.value!!.map { it.id }) }
        text(R.string.select_all).performClick()
        composeRule.onNodeWithText(deleteBar(2)).assertIsDisplayed()
        text(R.string.review_with_swipe).performClick()
        composeRule.runOnIdle { assertEquals(listOf(listOf(mediaItem(3).key, mediaItem(1).key) to "smartCategory.pets"), reviewed) }

        // Saved from Apps: the delete bar counts its marks only, and the note says it is a file name guess.
        composeRule.onNodeWithText(chip(R.string.saved_from_apps, 1)).performClick()
        composeRule.onNodeWithText(deleteBar(1)).assertIsDisplayed()
        text(R.string.detected_by_file_name_heuristics_may_include_some_camera_pho).assertIsDisplayed()
        // The open chip scrolls into view, also at 200 % font where the row is wider than the screen.
        composeRule.waitForIdle()
        assertInside(name, chip(R.string.saved_from_apps, 1))
        save("smart_${name}_saved_from_apps")

        // A search from the keyboard: the message shows, the chips hide, and the deck key is null.
        searchFor("dog")
        composeRule.onNode(hasSetTextAction()).performImeAction()
        waitFor(string(R.string.using_label_search_across_scanned_photos))
        waitForNo(chip(R.string.pets, 2))
        composeRule.runOnIdle { assertEquals(listOf(3L, 1L), vm.visible.value!!.map { it.id }) }
        text(R.string.detected_by_file_name_heuristics_may_include_some_camera_pho).assertDoesNotExist()
        save("smart_${name}_search")
        text(R.string.review_with_swipe).performClick()
        composeRule.runOnIdle { assertEquals(null, reviewed.last().second) }

        // An unsupported search from the Search button: the message, then No Matching Photos.
        searchFor("no dog")
        composeRule.onNodeWithContentDescription(string(R.string.search)).performClick()
        waitFor(string(R.string.these_words_do_not_form_a_supported_label_search_try_visible))
        text(R.string.no_matching_photos).assertIsDisplayed()
        text(R.string.submit_a_content_search_or_try_different_words).assertIsDisplayed()
        save("smart_${name}_no_match")

        // Clear ends the search: the chips come back.
        composeRule.onNodeWithContentDescription(string(R.string.clear)).performClick()
        waitFor(chip(R.string.pets, 2))

        // A new setting offers a rescan.
        runBlocking { preferences.set(PrefKeys.smartCategorySensitivity, CategorySensitivity.Strict.name) }
        waitFor(context.getString(R.string.cleanup_blurry_sensitivity_changed, string(R.string.balanced), string(R.string.strict)))
        save("smart_${name}_rescan_offer")
        partial = true
        waitFor(string(R.string.limited_photo_access))
        save("smart_${name}_partial")
    }

    @Test fun light() = render("light", Appearance.Light)

    @Test fun dark() = render("dark", Appearance.Dark)

    @Test @Config(qualifiers = "+ar") fun arabic() = render("ar", Appearance.System)

    @Test @Config(fontScale = 2f) fun largeFont() = render("font200", Appearance.Light)
}
