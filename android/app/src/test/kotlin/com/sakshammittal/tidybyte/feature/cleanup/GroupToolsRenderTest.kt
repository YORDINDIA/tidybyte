package com.sakshammittal.tidybyte.feature.cleanup

import android.graphics.Bitmap
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sakshammittal.tidybyte.R
import com.sakshammittal.tidybyte.core.designsystem.theme.Appearance
import com.sakshammittal.tidybyte.core.designsystem.theme.TidyTheme
import com.sakshammittal.tidybyte.core.media.api.AccessState
import com.sakshammittal.tidybyte.core.media.api.MediaAccess
import com.sakshammittal.tidybyte.core.media.api.MediaItem
import com.sakshammittal.tidybyte.core.media.delete.CleanupDeleteFlow
import com.sakshammittal.tidybyte.fakes.FakeAccessRepository
import com.sakshammittal.tidybyte.fakes.FakeCleanupLedger
import com.sakshammittal.tidybyte.fakes.FakeMediaMutations
import com.sakshammittal.tidybyte.fakes.FakeMediaRepository
import com.sakshammittal.tidybyte.fakes.FakeScanRepository
import com.sakshammittal.tidybyte.fakes.FakeThumbnailLoader
import com.sakshammittal.tidybyte.fakes.mediaItem
import com.sakshammittal.tidybyte.feature.cleanup.bursts.BurstScanner
import com.sakshammittal.tidybyte.feature.cleanup.bursts.BurstsScreen
import com.sakshammittal.tidybyte.feature.cleanup.bursts.BurstsViewModel
import com.sakshammittal.tidybyte.feature.cleanup.common.Selection
import com.sakshammittal.tidybyte.feature.cleanup.duplicates.DuplicateScanner
import com.sakshammittal.tidybyte.feature.cleanup.duplicates.DuplicatesScreen
import com.sakshammittal.tidybyte.feature.cleanup.duplicates.DuplicatesViewModel
import java.io.File
import kotlin.math.abs
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * AND-23 and AND-27 on screen: each state of Duplicates and Bursts (idle, scanning, error, empty, results, compare,
 * partial access) in light, dark, Arabic and 200 % font, with a click on each control. Layout checks: Start Scan is
 * centered and no button leaves the screen. With `TIDY_SCREENSHOTS=/abs/dir` it also writes PNGs for a visual check.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [30], qualifiers = "w412dp-h915dp-xhdpi")
class GroupToolsRenderTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val outDir: File? = System.getenv("TIDY_SCREENSHOTS")?.let(::File)?.also { it.mkdirs() }
    private val context = ApplicationProvider.getApplicationContext<android.content.Context>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var now = 0L
    private val scans = FakeScanRepository(scope) { ++now }
    private val access = FakeAccessRepository()
    private val mutations = FakeMediaMutations()
    private val media = FakeMediaRepository()
    private val flow = CleanupDeleteFlow(media, access, mutations, FakeCleanupLedger())
    private val colors = listOf(0xFF6B8E5A, 0xFF3E6B8A, 0xFFB07A4F).map { it.toInt() }
    private val thumbnails = FakeThumbnailLoader(thumbnail = { item ->
        Bitmap.createBitmap(40, 30, Bitmap.Config.ARGB_8888).apply { eraseColor(colors[(item.id % 3).toInt()]) }.asImageBitmap()
    })

    /** RootScaffold's partial access flag. */
    private var partial by mutableStateOf(false)

    /** What the scan lambdas do: wait on [hold], fail, or find what the maps say. */
    private var hold: CompletableDeferred<Unit>? = null
    private var fail = false

    private suspend fun step() {
        hold?.await()
        if (fail) error("Disk read failed")
    }

    @After
    fun tearDown() = scope.cancel()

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

    /** The label's own text node lays out on one line: a segment label never breaks mid-word. */
    private fun assertOneLine(name: String, label: Int) {
        val layouts = mutableListOf<TextLayoutResult>()
        composeRule.onNodeWithText(string(label), useUnmergedTree = true).performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        assertEquals("$name ${string(label)} lines", 1, layouts.single().lineCount)
    }

    private fun assertInside(name: String, vararg labels: String) {
        val root = composeRule.onRoot().fetchSemanticsNode().boundsInRoot
        labels.forEach { label ->
            composeRule.onAllNodesWithText(label, substring = true).fetchSemanticsNodes().forEach {
                assertTrue("$name '$label' ${it.boundsInRoot} inside $root", it.boundsInRoot.left >= 0f && it.boundsInRoot.right <= root.right)
            }
        }
    }

    /** Idle, scanning, error (Try Again), empty (Scan Again), then results from [found]. */
    private fun scanThroughStates(name: String, found: () -> Unit, empty: () -> Unit) {
        text(R.string.start_scan).assertIsDisplayed()
        save("${name}_idle")
        assertCentered(name, R.string.start_scan)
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
        waitFor(string(R.string.compare))
    }

    // Duplicates: 1 and 2 are exact copies, 4 and 5 look the same; 3 matches nothing.

    private val dupItems = (1L..5).map { mediaItem(it) }
    private var shas = emptyMap<String, String>()
    private var aHashes = emptyMap<String, Long>()

    private fun showDuplicates(appearance: Appearance) {
        media.library = dupItems
        val scanner = DuplicateScanner(
            sha256 = { step(); shas[it.key] },
            aHash = { aHashes[it.key] },
            embedding = { floatArrayOf(1f, 0f) },
        )
        val vm = DuplicatesViewModel(SavedStateHandle(), scans, media, access, flow, scope, scanner)
        composeRule.setContent { TidyTheme(appearance) { DuplicatesScreen(vm, scans, thumbnails, onBack = {}, partialAccess = partial) } }
    }

    private fun renderDuplicates(name: String, appearance: Appearance) {
        showDuplicates(appearance)
        // The three scan types, each on one line with the check icon of the selected one, and its description.
        listOf(R.string.exact, R.string.visual, R.string.all).forEach {
            text(it).performClick()
            assertOneLine(name, it)
        }
        text(R.string.all).performClick()
        text(R.string.runs_both_exact_and_visual_matching).assertIsDisplayed()
        scanThroughStates(
            "duplicates_$name",
            found = {
                shas = mapOf(dupItems[0].key to "a", dupItems[1].key to "a", dupItems[2].key to "b", dupItems[3].key to "c", dupItems[4].key to "d")
                // aHash 0 is the flat-image sentinel that pairs with every photo: keep it out.
                val near = 0x00FF_00FFL
                aHashes = mapOf(
                    dupItems[0].key to near,
                    dupItems[1].key to near,
                    dupItems[2].key to (near xor 0xFFFF_0000_0000L),
                    dupItems[3].key to near.inv(),
                    dupItems[4].key to near.inv(),
                )
            },
            empty = { shas = dupItems.associate { it.key to it.key } },
        )
        text(R.string.visual_matches_are_not_selected_open_a_group_to_pick_or_tap).assertIsDisplayed()
        text(R.string.visual).assertIsDisplayed()
        val deleteOne = context.resources.getQuantityString(R.plurals.delete_n, 1, 1)
        assertInside(name, string(R.string.compare), string(R.string.select), string(R.string.cleanup_deselect), deleteOne, string(R.string.new_scan))
        save("duplicates_${name}_results")
        // Select on the visual group marks it; Deselect unmarks it.
        composeRule.onAllNodesWithText(string(R.string.select)).onFirst().performClick()
        composeRule.onAllNodesWithText(string(R.string.cleanup_deselect)).fetchSemanticsNodes().let { assertEquals(2, it.size) }
        text(R.string.deselect_all).performClick()
        text(R.string.select_all).assertIsDisplayed()
        // Compare opens the pager; back closes it.
        composeRule.onAllNodesWithText(string(R.string.compare)).onFirst().performClick()
        composeRule.onNodeWithText(context.getString(R.string.n_of_n, 1, 2)).assertIsDisplayed()
        save("duplicates_${name}_compare")
        composeRule.onNodeWithContentDescription(string(R.string.designsystem_back)).performClick()
        text(R.string.new_scan).assertIsDisplayed()
        // Delete on a group asks first.
        composeRule.onAllNodesWithText(deleteOne).onFirst().performClick()
        composeRule.onNode(isDialog()).assertIsDisplayed()
        text(R.string.cancel).performClick()
        // Partial access: the banner shows over the results.
        access.current.value = AccessState(MediaAccess.Partial, canManageMedia = false, canNotify = false)
        partial = true
        waitFor(string(R.string.limited_photo_access))
        save("duplicates_${name}_partial")
        // New Scan shows the scan types again.
        text(R.string.new_scan).performClick()
        text(R.string.start_scan).assertIsDisplayed()
        text(R.string.exact).assertIsDisplayed()
    }

    @Test fun duplicatesLight() = renderDuplicates("light", Appearance.Light)

    @Test fun duplicatesDark() = renderDuplicates("dark", Appearance.Dark)

    @Test @Config(qualifiers = "+ar") fun duplicatesArabic() = renderDuplicates("ar", Appearance.System)

    @Test @Config(fontScale = 2f) fun duplicatesLargeFont() = renderDuplicates("font200", Appearance.Light)

    /** A long locale at font scale 2: "Визуальные" shrinks to fit its segment instead of breaking mid-word. */
    @Test
    @Config(qualifiers = "+ru", fontScale = 2f)
    fun duplicatesScanTypesStayOnOneLineInALongLocale() {
        showDuplicates(Appearance.Light)
        listOf(R.string.exact, R.string.visual, R.string.all).forEach {
            text(it).performClick()
            assertOneLine("ru_font200", it)
        }
        save("duplicates_ru_font200_idle")
    }

    // Bursts: a Pixel burst with a cover, and a rapid run that the dHash confirms.

    private fun frame(id: Long, name: String, path: String, atMs: Long) = mediaItem(id, displayName = name, relativePath = path, dateTakenMs = atMs)

    private val pixel = listOf(
        frame(1, "00000IMG_00000_BURST20240101120000123.jpg", "DCIM/Camera/", 1_000),
        frame(2, "00001IMG_00001_BURST20240101120000123_COVER.jpg", "DCIM/Camera/", 1_100),
        frame(3, "00002IMG_00002_BURST20240101120000123.jpg", "DCIM/Camera/", 1_200),
    )
    private val rapid = (4L..6).map { frame(it, "IMG_100$it.jpg", "DCIM/Rapid/", 900_000 + (it - 4) * 300) }
    private val single = frame(7, "IMG_3000.jpg", "DCIM/Camera/", 5_000_000)

    private fun showBursts(appearance: Appearance): BurstsViewModel {
        val scanner = BurstScanner { step(); 0x0F0FL }
        val vm = BurstsViewModel(SavedStateHandle(), scans, media, access, flow, scope, scanner)
        composeRule.setContent { TidyTheme(appearance) { BurstsScreen(vm, scans, thumbnails, onBack = {}, partialAccess = partial) } }
        return vm
    }

    private fun renderBursts(name: String, appearance: Appearance) {
        // Only the rapid run is hashed, so the hold and the failure need it in the library.
        media.library = rapid + single
        showBursts(appearance)
        scanThroughStates(
            "bursts_$name",
            found = { media.library = pixel + rapid + single },
            empty = { media.library = listOf(single) },
        )
        composeRule.onNodeWithText(context.resources.getQuantityString(R.plurals.n_burst_group, 2, 2)).assertIsDisplayed()
        text(R.string.platform_kept_iphone_s_pick).assertIsDisplayed()
        text(R.string.kept_last_frame).assertIsDisplayed()
        assertInside(name, string(R.string.compare), string(R.string.cleanup_deselect), string(R.string.auto_clean), string(R.string.scan_again))
        save("bursts_${name}_results")
        composeRule.onAllNodesWithText(string(R.string.compare)).onFirst().performClick()
        composeRule.onNodeWithText(context.getString(R.string.n_of_n, 1, 3)).assertIsDisplayed()
        save("bursts_${name}_compare")
        composeRule.onNodeWithContentDescription(string(R.string.designsystem_back)).performClick()
        access.current.value = AccessState(MediaAccess.Partial, canManageMedia = false, canNotify = false)
        partial = true
        waitFor(string(R.string.limited_photo_access))
        save("bursts_${name}_partial")
    }

    @Test fun burstsLight() = renderBursts("light", Appearance.Light)

    @Test fun burstsDark() = renderBursts("dark", Appearance.Dark)

    @Test @Config(qualifiers = "+ar") fun burstsArabic() = renderBursts("ar", Appearance.System)

    @Test @Config(fontScale = 2f) fun burstsLargeFont() = renderBursts("font200", Appearance.Light)

    /** SAFE-19: the summary names an unknown size the way the grids do, not with a dash. */
    @Test
    fun burstsSummaryShowsAnUnknownSize() {
        media.library = listOf(pixel[0].copy(sizeBytes = 0)) + pixel.drop(1) + rapid + single
        showBursts(Appearance.Light)
        text(R.string.start_scan).performClick()
        waitFor(string(R.string.auto_clean))
        waitFor(string(R.string.size_unknown))
    }

    /**
     * LF-04 (iOS `BurstCleanerView.swift:160-190`): a delete with the pager open shows the pager again on the frames
     * that are left; when the burst is down to one photo the pager closes. Never a dead pager.
     */
    @Test
    fun burstPagerFollowsADeleteInsideIt() {
        media.library = pixel + rapid + single
        val vm = showBursts(Appearance.Light)
        text(R.string.start_scan).performClick()
        waitFor(string(R.string.auto_clean))
        fun burst() = vm.groups.first { pixel[1].key in it.keys }
        fun deleteMarked(marked: MediaItem) {
            composeRule.runOnIdle {
                vm.select(burst(), Selection(setOf(marked.key)))
                vm.deleteSelected()
            }
            composeRule.onNodeWithText(context.resources.getQuantityString(R.plurals.delete_n_item, 1, 1)).performClick()
            composeRule.waitForIdle()
        }
        composeRule.runOnIdle { vm.open(burst()) }
        composeRule.onNodeWithText(context.getString(R.string.n_of_n, 1, 3)).assertIsDisplayed()
        // The delete runs in the app scope, outside the compose clock: wait for its result, not for idle.
        deleteMarked(pixel[0])
        waitFor(context.getString(R.string.n_of_n, 1, 2))
        composeRule.onNodeWithText(context.getString(R.string.n_of_n, 1, 2)).assertIsDisplayed()
        deleteMarked(pixel[2])
        composeRule.waitUntil(5_000) {
            composeRule.onAllNodesWithText(context.getString(R.string.n_of_n, 1, 2)).fetchSemanticsNodes().isEmpty()
        }
        composeRule.onAllNodesWithText(context.getString(R.string.n_of_n, 1, 2)).assertCountEquals(0)
        composeRule.onAllNodesWithText(context.getString(R.string.n_of_n, 1, 1)).assertCountEquals(0)
        composeRule.onNodeWithText(string(R.string.compare)).assertIsDisplayed()
    }

    /** Restore on the delete snackbar brings the frames back, and the collapse notice never shows. */
    @Test
    fun restoreAfterAutoCleanShowsNoCollapseNotice() {
        media.library = pixel + rapid + single
        val vm = showBursts(Appearance.Light)
        text(R.string.start_scan).performClick()
        waitFor(string(R.string.auto_clean))
        text(R.string.auto_clean).performClick()
        composeRule.onNodeWithText(context.resources.getQuantityString(R.plurals.delete_n_item, 4, 4)).performClick()
        waitFor(context.resources.getQuantityString(R.plurals.cleanup_moved_n_items_to_trash, 4, 4))
        text(R.string.cleanup_restore).performClick()
        val notice = context.getString(R.string.n_bursts_cleaned_down_to_single_photos, 2)
        composeRule.onAllNodesWithText(notice).assertCountEquals(0)
        waitFor(context.resources.getQuantityString(R.plurals.n_burst_group, 2, 2))
        composeRule.mainClock.advanceTimeBy(11_000)
        composeRule.onAllNodesWithText(notice).assertCountEquals(0)
        composeRule.runOnIdle { assertEquals(0, vm.collapsed) }
    }

    /** Auto-Clean asks, trashes every frame but the keepers, and then says the bursts are down to single photos. */
    @Test
    fun autoCleanTrashesTheSuggestionAndShowsTheCollapseNotice() {
        media.library = pixel + rapid + single
        val vm = showBursts(Appearance.Light)
        text(R.string.start_scan).performClick()
        waitFor(string(R.string.auto_clean))
        text(R.string.auto_clean).performClick()
        composeRule.onNode(isDialog()).assertIsDisplayed()
        composeRule.onNodeWithText(context.resources.getQuantityString(R.plurals.delete_n_item, 4, 4)).performClick()
        waitFor(context.resources.getQuantityString(R.plurals.cleanup_moved_n_items_to_trash, 4, 4))
        val sent = (pixel - pixel[1] + rapid - rapid[2]).map(MediaItem::key).toSet()
        assertEquals(listOf(FakeMediaMutations.Call.Trash(sent)), mutations.calls.toList())
        // Both bursts are down to one photo: the list is empty, and the notice follows the delete snackbar.
        text(R.string.cleanup_nothing_found).assertIsDisplayed()
        // The delete snackbar is Long (10 s); the notice (Short, 4 s) follows it.
        composeRule.mainClock.advanceTimeBy(11_000)
        composeRule.onNodeWithText(context.getString(R.string.n_bursts_cleaned_down_to_single_photos, 2)).assertIsDisplayed()
        save("bursts_collapse_notice")
        // The notice is Short (4 s); when it ends, the count is cleared.
        composeRule.mainClock.advanceTimeBy(5_000)
        composeRule.onAllNodesWithText(context.getString(R.string.n_bursts_cleaned_down_to_single_photos, 2)).assertCountEquals(0)
        composeRule.runOnIdle { assertEquals(0, vm.collapsed) }
    }
}
