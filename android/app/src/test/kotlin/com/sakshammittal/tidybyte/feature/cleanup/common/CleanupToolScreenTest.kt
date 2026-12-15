package com.sakshammittal.tidybyte.feature.cleanup.common

import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.LayoutDirection
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sakshammittal.tidybyte.R
import com.sakshammittal.tidybyte.core.data.api.ScanRun
import com.sakshammittal.tidybyte.core.designsystem.theme.Appearance
import com.sakshammittal.tidybyte.core.designsystem.theme.TidyTheme
import com.sakshammittal.tidybyte.core.media.api.CleanupTool
import com.sakshammittal.tidybyte.core.media.delete.CleanupDeleteFlow
import com.sakshammittal.tidybyte.fakes.FakeAccessRepository
import com.sakshammittal.tidybyte.fakes.FakeCleanupLedger
import com.sakshammittal.tidybyte.fakes.FakeMediaMutations
import com.sakshammittal.tidybyte.fakes.FakeMediaRepository
import com.sakshammittal.tidybyte.fakes.FakeScanRepository
import com.sakshammittal.tidybyte.fakes.mediaItem
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.map
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** AND-21: each shared tool state, and the delete flow from the bar to Restore, on a throwaway sample tool. */
@RunWith(AndroidJUnit4::class)
class CleanupToolScreenTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val scans = FakeScanRepository(scope)
    private val items = (1L..3).map { mediaItem(it) }
    private val media = FakeMediaRepository(items)
    private val mutations = FakeMediaMutations()
    private val ledger = FakeCleanupLedger()
    private val flow = CleanupDeleteFlow(media, FakeAccessRepository(), mutations, ledger)
    private var reviews = 0
    private var selection by mutableStateOf(Selection())
    private var gone by mutableStateOf(emptySet<String>())

    /** What the tool's ViewModel would own, with the app scope for the work. */
    private val delete = CleanupDeleteState(flow, TOOL, scope, onDeleted = { outcome ->
        val removed = outcome.credited.map { it.key } + outcome.dropped
        gone = gone + removed
        selection = selection.without(removed)
    })

    /** The sample scan; the default finds all three items at once. */
    private var scan: suspend ScanRun<Unit>.() -> List<Long> = { items.map { it.id } }

    @After
    fun tearDown() = scope.cancel()

    @Composable
    private fun SampleTool(partial: Boolean, skipped: Int) {
        val results = remember { scans.result(TOOL, STAMP, ListSerializer(Long.serializer())) }
        val saved by results.collectAsStateWithLifecycle(null)
        val phase = rememberToolPhase(scans, TOOL, remember { results.map { it?.value?.size } })
        val found = saved?.value.orEmpty().map { mediaItem(it) }.filter { it.key !in gone }
        val selected = found.filter { it.key in selection }
        val snackbar = remember { SnackbarHostState() }
        CleanupDeleteEffects(delete, snackbar)
        CleanupToolScreen(
            title = "Sample",
            icon = R.drawable.ic_screenshot,
            explainer = "Finds sample items.",
            emptyBody = "No sample items.",
            phase = phase,
            selected = selected,
            onDelete = { delete.request(selected) },
            snackbar = snackbar,
            onScan = { scans.start(TOOL, STAMP, ListSerializer(Long.serializer()), Unit.serializer(), scan) },
            onCancel = { scans.cancel(TOOL) },
            onBack = {},
            partialAccess = partial,
            skipped = skipped,
            onReviewInSwipe = { reviews++ },
        ) {
            Column {
                found.forEach { item ->
                    Text(item.displayName, Modifier.toggleable(item.key in selection) { selection = selection.toggle(item.key) })
                }
            }
        }
    }

    private fun show(appearance: Appearance = Appearance.System, partial: Boolean = false, skipped: Int = 0): LayoutDirection {
        lateinit var direction: LayoutDirection
        composeRule.setContent {
            TidyTheme(appearance) {
                direction = LocalLayoutDirection.current
                SampleTool(partial, skipped)
            }
        }
        return direction
    }

    private fun text(id: Int) = composeRule.onNodeWithText(context.getString(id))
    private fun waitFor(value: String) = composeRule.waitUntil(5_000) {
        composeRule.onAllNodes(androidx.compose.ui.test.hasText(value)).fetchSemanticsNodes().isNotEmpty()
    }

    private fun scanToResults() {
        text(R.string.start_scan).performClick()
        waitFor("IMG_1.jpg")
    }

    @Test
    fun phaseOrder() {
        val boom = IllegalStateException("x")
        assertEquals(ToolPhase.Scanning(0.5f), ToolPhase.of(0.5f, boom, counted = true, resultCount = 3))
        assertEquals(ToolPhase.Failed(boom), ToolPhase.of(null, boom, counted = true, resultCount = 3))
        assertEquals(ToolPhase.Loading, ToolPhase.of(null, null, counted = false, resultCount = null))
        assertEquals(ToolPhase.Idle, ToolPhase.of(null, null, counted = true, resultCount = null))
        assertEquals(ToolPhase.Empty, ToolPhase.of(null, null, counted = true, resultCount = 0))
        assertEquals(ToolPhase.Results, ToolPhase.of(null, null, counted = true, resultCount = 2))
    }

    @Test
    fun idleShowsTheExplainerAndStartScan() {
        assertEquals(LayoutDirection.Ltr, show(Appearance.Light))
        composeRule.onNodeWithText("Finds sample items.").assertIsDisplayed()
        text(R.string.start_scan).assertIsDisplayed()
    }

    @Test
    fun scanningShowsThePercentAndCancelStopsIt() {
        val hold = CompletableDeferred<Unit>()
        scan = {
            progress(0.37f)
            hold.await()
            emptyList()
        }
        show()
        text(R.string.start_scan).performClick()
        waitFor("37%")
        text(R.string.scanning).assertIsDisplayed()
        text(R.string.cancel).performClick()
        waitFor(context.getString(R.string.start_scan))
        composeRule.onNodeWithText("37%").assertDoesNotExist()
    }

    @Test
    fun emptyResultShowsNothingFoundAndScanAgain() {
        scan = { emptyList() }
        show(Appearance.Dark)
        text(R.string.start_scan).performClick()
        waitFor(context.getString(R.string.cleanup_nothing_found))
        composeRule.onNodeWithText("No sample items.").assertIsDisplayed()
        text(R.string.scan_again).assertIsDisplayed()
    }

    /** A scan that could not check its items (for example no embedder) must not read as a clean "Nothing found". */
    @Test
    fun emptyResultShowsTheSkippedCount() {
        scan = { emptyList() }
        show(skipped = 249)
        text(R.string.start_scan).performClick()
        waitFor(context.getString(R.string.cleanup_nothing_found))
        composeRule.onNodeWithText(context.resources.getQuantityString(R.plurals.cleanup_n_skipped, 249, 249)).assertIsDisplayed()
        composeRule.onNodeWithText("No sample items.").assertDoesNotExist()
        text(R.string.scan_again).assertIsDisplayed()
    }

    @Test
    fun emptyResultWithNothingSkippedSaysNoCount() {
        scan = { emptyList() }
        show()
        text(R.string.start_scan).performClick()
        waitFor(context.getString(R.string.cleanup_nothing_found))
        composeRule.onNodeWithText(context.resources.getQuantityString(R.plurals.cleanup_n_skipped, 0, 0)).assertDoesNotExist()
    }

    @Test
    fun failedScanShowsTheErrorAndTryAgainScansAgain() {
        scan = { error("Disk read failed") }
        show()
        text(R.string.start_scan).performClick()
        waitFor(context.getString(R.string.something_went_wrong))
        composeRule.onNodeWithText("Disk read failed").assertIsDisplayed()
        scan = { items.map { it.id } }
        text(R.string.try_again).performClick()
        waitFor("IMG_1.jpg")
    }

    /** PRD §3.0: under partial access the banner and "N skipped" show; Review with Swipe works. */
    @Test
    fun resultsShowBannerSkippedAndReviewWithSwipe() {
        show(partial = true, skipped = 4)
        scanToResults()
        text(R.string.limited_photo_access).assertIsDisplayed()
        composeRule.onNodeWithText(context.resources.getQuantityString(R.plurals.cleanup_n_skipped, 4, 4)).assertIsDisplayed()
        text(R.string.review_with_swipe).performClick()
        composeRule.runOnIdle { assertEquals(1, reviews) }
    }

    @Test
    @Config(qualifiers = "ar")
    fun resultsRenderRightToLeft() {
        assertEquals(LayoutDirection.Rtl, show())
        scanToResults()
        text(R.string.review_with_swipe).assertIsDisplayed()
    }

    /** SAFE-03: the bar only asks; nothing reaches the trash before the confirm. SAFE-20: Restore sends that batch. */
    @Test
    fun safe03_nothingIsTrashedBeforeConfirmAndRestoreSendsThatBatch() {
        show()
        scanToResults()
        composeRule.onNodeWithText("IMG_1.jpg").performClick()
        composeRule.onNodeWithText("IMG_3.jpg").performClick()
        composeRule.onNodeWithText(context.resources.getQuantityString(R.plurals.delete_n, 2, 2), substring = true).performClick()
        composeRule.onNode(isDialog()).assertIsDisplayed()
        composeRule.runOnIdle { assertTrue(mutations.calls.isEmpty()) }
        composeRule.onNodeWithText(context.resources.getQuantityString(R.plurals.delete_n_item, 2, 2)).performClick()
        waitFor(context.resources.getQuantityString(R.plurals.cleanup_moved_n_items_to_trash, 2, 2))
        val batch = setOf(items[0].key, items[2].key)
        assertEquals(listOf(FakeMediaMutations.Call.Trash(batch)), mutations.calls.toList())
        composeRule.onNodeWithText("IMG_1.jpg").assertDoesNotExist()
        text(R.string.cleanup_restore).performClick()
        composeRule.waitUntil(5_000) { mutations.calls.size == 2 }
        assertEquals(FakeMediaMutations.Call.Restore(batch), mutations.calls[1])
    }

    /** PRD §3.0: Cancel is silent. */
    @Test
    fun cancelSendsNothingAndSaysNothing() {
        show()
        scanToResults()
        composeRule.onNodeWithText("IMG_2.jpg").performClick()
        composeRule.onNodeWithText(context.resources.getQuantityString(R.plurals.delete_n, 1, 1), substring = true).performClick()
        text(R.string.cancel).performClick()
        composeRule.onNode(isDialog()).assertDoesNotExist()
        composeRule.runOnIdle { assertTrue(mutations.calls.isEmpty()) }
        composeRule.onNodeWithText("IMG_2.jpg").assertIsDisplayed()
    }

    /** SAFE-08: a declined system dialog keeps the items and the selection, and says "Nothing was deleted." */
    @Test
    fun safe08_declineKeepsTheSelection() {
        mutations.declined = true
        show()
        scanToResults()
        composeRule.onNodeWithText("IMG_2.jpg").performClick()
        val bar = context.resources.getQuantityString(R.plurals.delete_n, 1, 1)
        composeRule.onNodeWithText(bar, substring = true).performClick()
        composeRule.onNodeWithText(context.resources.getQuantityString(R.plurals.delete_n_item, 1, 1)).performClick()
        waitFor(context.getString(R.string.nothing_was_deleted))
        composeRule.onNodeWithText("IMG_2.jpg").assertIsDisplayed()
        composeRule.onNodeWithText(bar, substring = true).assertIsDisplayed()
    }

    private companion object {
        val TOOL = CleanupTool.Screenshots
        const val STAMP = "v1"
    }
}
