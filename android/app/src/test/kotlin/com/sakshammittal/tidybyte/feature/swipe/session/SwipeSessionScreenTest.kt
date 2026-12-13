package com.sakshammittal.tidybyte.feature.swipe.session

import android.content.Context
import android.graphics.Bitmap
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sakshammittal.tidybyte.R
import com.sakshammittal.tidybyte.core.designsystem.theme.Appearance
import com.sakshammittal.tidybyte.core.designsystem.theme.TidyTheme
import com.sakshammittal.tidybyte.core.media.api.MediaItem
import com.sakshammittal.tidybyte.core.media.api.SwipeFilter
import com.sakshammittal.tidybyte.fakes.FakeMediaMutations.Call
import com.sakshammittal.tidybyte.fakes.FakeThumbnailLoader
import com.sakshammittal.tidybyte.fakes.mediaItem
import com.sakshammittal.tidybyte.feature.swipe.deck.DeckAction
import com.sakshammittal.tidybyte.feature.swipe.deck.DeckCard
import com.sakshammittal.tidybyte.feature.swipe.deck.SwipeCardDeck
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowDialog
import java.io.File

/**
 * The session screen: every state in light, dark, Arabic and 200 % font, then the controls on a real ViewModel. With
 * `TIDY_SCREENSHOTS=/abs/dir` it also writes PNGs for a visual check.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [30], qualifiers = "w412dp-h915dp-xhdpi")
class SwipeSessionScreenTest {
    @get:Rule val composeRule = createAndroidComposeRule<ComponentActivity>()
    @get:Rule val temp = TemporaryFolder()

    private val outDir: File? = System.getenv("TIDY_SCREENSHOTS")?.let(::File)?.also { it.mkdirs() }
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val library = (1L..4L).map { mediaItem(it, dateTakenMs = (10 - it) * 1000) }
    private val scope = CoroutineScope(SupervisorJob())
    private val sessions = mutableListOf<SwipeSessionViewModel>()
    private var h: SessionHarness? = null
    private var exits = 0
    private val loader = FakeThumbnailLoader(thumbnail = { Bitmap.createBitmap(40, 30, Bitmap.Config.ARGB_8888).apply { eraseColor(0xFF3E6B8A.toInt()) }.asImageBitmap() })

    @After fun tearDown() {
        sessions.forEach { it.viewModelScope.cancel() }
        scope.cancel()
        h?.close()
    }

    private fun text(id: Int, vararg args: Any) = context.getString(id, *args)
    private fun plural(id: Int, count: Int) = context.resources.getQuantityString(id, count, count)

    private fun save(name: String) {
        val dir = outDir ?: return
        composeRule.waitForIdle()
        val bitmap = composeRule.onRoot().captureToImage().asAndroidBitmap()
        File(dir, "session_$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun saveDialog(name: String) {
        val dir = outDir ?: return
        composeRule.waitForIdle()
        val view = ShadowDialog.getLatestDialog().window!!.decorView
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888).also { view.draw(android.graphics.Canvas(it)) }
        File(dir, "session_$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    /**
     * Waits for [condition] while it runs the main looper: Room answers from its own threads through
     * `Dispatchers.Main`, which `waitUntil` does not drain here.
     */
    private fun await(condition: () -> Boolean) {
        val end = System.currentTimeMillis() + 5_000
        while (!condition()) {
            check(System.currentTimeMillis() < end) { "Condition still false after 5 s" }
            shadowOf(Looper.getMainLooper()).idle()
            composeRule.waitForIdle()
            Thread.sleep(5)
        }
        composeRule.waitForIdle()
    }

    private fun shown(text: String) = composeRule.onNodeWithText(text).performScrollTo().assertIsDisplayed()

    // Every state, rendered

    private fun renderStates(name: String, appearance: Appearance) {
        var state by mutableIntStateOf(0)
        composeRule.setContent {
            TidyTheme(appearance) {
                val snackbar = remember { SnackbarHostState() }
                val end = SessionEnd.entries.getOrNull(state - 2)
                SessionScaffold(
                    position = 2,
                    total = if (state == 1) 4 else 0,
                    marked = if (state == 2 || state == 6) 3 else 0,
                    onReview = {},
                    onExit = {},
                    error = "Disk full".takeIf { state == 6 },
                    onRetry = {},
                    onDismissError = {},
                    snackbar = snackbar,
                ) {
                    when {
                        state == 0 -> CircularProgressIndicator(Modifier.align(Alignment.Center))
                        state == 1 -> SwipeCardDeck(
                            cards = library.take(3).map { DeckCard(it) },
                            canUndo = true,
                            onDecide = { _, _ -> },
                            onUndo = {},
                            loader = loader,
                            snackbar = snackbar,
                            reduceMotion = false,
                            hapticsEnabled = false,
                            showZoomHint = false,
                            onZoomHintShown = {},
                            modifier = Modifier.fillMaxSize(),
                            reviewReason = "Blurry",
                        )
                        state == 6 -> Box(Modifier)
                        state == 7 -> ExitDialog(3, saved = true, onDelete = {}, onKeepForLater = {}, onKeepAll = {}, onCancel = {})
                        end != null -> SessionEndPanel(end, startOverBlocked = end == SessionEnd.CaughtUp, {}, {}, {})
                        else -> Box(Modifier)
                    }
                }
            }
        }
        composeRule.waitForIdle()
        save("${name}_loading")

        composeRule.runOnIdle { state = 1 }
        composeRule.onNodeWithText(text(R.string.n_of_n, 2, 4)).assertIsDisplayed()
        save("${name}_deck")

        composeRule.runOnIdle { state = 2 }
        shown(text(R.string.swipe_deck_gone_title))
        shown(text(R.string.swipe_deck_gone_body))
        shown(text(R.string.swipe_go_back))
        save("${name}_lost")

        composeRule.runOnIdle { state = 3 }
        shown(text(R.string.all_photos_reviewed))
        shown(text(R.string.try_another_filter))
        save("${name}_all_reviewed")

        composeRule.runOnIdle { state = 4 }
        shown(text(R.string.every_photo_in_this_deck_has_a_decision_start_over_to_review))
        composeRule.onNodeWithText(text(R.string.start_over)).performScrollTo().assertIsNotEnabled()
        shown(text(R.string.swipe_start_over_after_moves))
        save("${name}_caught_up")

        composeRule.runOnIdle { state = 5 }
        shown(text(R.string.no_more_photos_to_review_with_this_filter))
        shown(text(R.string.try_again))
        save("${name}_empty")

        composeRule.runOnIdle { state = 6 }
        composeRule.onNodeWithText(text(R.string.deletion_error)).assertIsDisplayed()
        composeRule.onNodeWithText(context.resources.getQuantityString(R.plurals.failed_to_delete_n_photo_x, 3, 3, "Disk full")).assertIsDisplayed()
        composeRule.onNodeWithText(text(R.string.close)).assertIsDisplayed()
        composeRule.onNodeWithContentDescription(text(R.string.review_marked_items), substring = true).assertIsDisplayed()
        save("${name}_error")

        composeRule.runOnIdle { state = 7 }
        composeRule.onNodeWithText(plural(R.plurals.n_item_marked_for_deletion, 3)).assertIsDisplayed()
        composeRule.onNodeWithText(plural(R.plurals.delete_n_item, 3)).assertIsDisplayed()
        composeRule.onNodeWithText(text(R.string.cancel)).assertIsDisplayed()
        saveDialog("${name}_exit_dialog")
    }

    @Test fun statesLight() = renderStates("light", Appearance.Light)

    @Test fun statesDark() = renderStates("dark", Appearance.Dark)

    @Test @Config(qualifiers = "+ar") fun statesArabic() = renderStates("ar", Appearance.System)

    @Test @Config(fontScale = 2f) fun statesLargeFont() = renderStates("font200", Appearance.Light)

    // The controls, on a real ViewModel

    private fun open(items: List<MediaItem> = library, filter: SwipeFilter = SwipeFilter.AllMedia): SwipeSessionViewModel {
        val harness = SessionHarness(scope, items, temp.newFolder()).also { h = it }
        val vm = harness.session(filter).also { sessions += it }
        composeRule.setContent { TidyTheme { SwipeSession(vm, harness.media, loader, onExit = { exits++ }) } }
        await { vm.upcoming != null && vm.settings.value != null }
        composeRule.waitForIdle()
        return vm
    }

    private fun SwipeSessionViewModel.act(block: SwipeSessionViewModel.() -> Unit) {
        composeRule.runOnIdle { block() }
        var written = false
        scope.launch(Dispatchers.Main) {
            idle()
            written = true
        }
        await { written }
    }

    @Test
    fun aMarkShowsNoBannerOverTheNextCardAndTheActionRowUndoesIt() {
        // The next card is a favorite: the mark banner used to sit on top of its badge.
        val vm = open(library.mapIndexed { i, item -> if (i == 1) item.copy(isFavorite = true) else item })
        composeRule.onNodeWithText(text(R.string.n_of_n, 1, 4)).assertIsDisplayed()
        vm.act { decide(top, DeckAction.Delete) }
        composeRule.onNodeWithText(text(R.string.n_of_n, 2, 4)).assertIsDisplayed()
        save("after_mark")
        composeRule.onAllNodes(hasText(text(R.string.marked_for_deletion))).fetchSemanticsNodes().let { assertTrue(it.isEmpty()) }
        assertNull(vm.notice)
        // The action-row Undo: its circle carries the name, the visible label is hidden from semantics.
        composeRule.onNodeWithContentDescription(text(R.string.undo)).performClick()
        await { vm.pending.isEmpty() }
        composeRule.onNodeWithText(text(R.string.n_of_n, 1, 4)).assertIsDisplayed()
    }

    @Test
    fun exitWithMarksShowsTheReviewAndItsExitAsksFirst() {
        val vm = open()
        vm.act { decide(top, DeckAction.Delete) }
        composeRule.onNodeWithText(text(R.string.exit)).performClick()
        shown(text(R.string.review_changes))
        shown(text(R.string.resume_session))
        composeRule.onNodeWithText(text(R.string.start_another_session)).performScrollTo().performClick()
        composeRule.onNodeWithText(plural(R.plurals.n_item_marked_for_deletion, 1)).assertIsDisplayed()
        composeRule.onAllNodes(hasText(text(R.string.keep_all_items))).fetchSemanticsNodes().size.let { assertEquals(2, it) }
        composeRule.onAllNodes(hasText(text(R.string.keep_all_items)))[1].performClick()
        await { exits == 1 }
        assertTrue(vm.pending.isEmpty())
    }

    @Test
    fun backAndTheTrashCountOpenTheDialogAndCancelStays() {
        val vm = open()
        vm.act { decide(top, DeckAction.Delete) }
        composeRule.runOnUiThread { composeRule.activity.onBackPressedDispatcher.onBackPressed() }
        composeRule.onNodeWithText(text(R.string.keep_for_later)).assertIsDisplayed()
        composeRule.onNodeWithText(text(R.string.cancel)).performClick()
        composeRule.onNodeWithContentDescription(text(R.string.review_marked_items), substring = true).performClick()
        await { composeRule.onAllNodes(hasText(plural(R.plurals.delete_n_item, 1))).fetchSemanticsNodes().isNotEmpty() }
        composeRule.onNodeWithText(plural(R.plurals.delete_n_item, 1)).performClick()
        await { vm.pending.isEmpty() && !vm.committing }
        assertEquals(Call.Trash(setOf(library[0].key)), h!!.mutations.calls.first())
        await { composeRule.onAllNodes(hasText(plural(R.plurals.swipe_moved_n_items_to_trash, 1))).fetchSemanticsNodes().isNotEmpty() }
        composeRule.onNodeWithText(text(R.string.swipe_restore), useUnmergedTree = true).performClick()
        await { h!!.mutations.calls.last() == Call.Restore(setOf(library[0].key)) }
        assertEquals(0, exits)
    }

    @Test
    fun backWithNoMarksLeaves() {
        open()
        composeRule.runOnUiThread { composeRule.activity.onBackPressedDispatcher.onBackPressed() }
        await { exits == 1 }
    }

    @Test
    fun theReviewShowsWhenTheCardsRunOutAndKeepForLaterLeaves() {
        val vm = open(library.take(1))
        vm.act { decide(top, DeckAction.Delete) }
        shown(text(R.string.review_changes))
        composeRule.onNodeWithText(text(R.string.go_to_cleanup_tools)).performScrollTo().performClick()
        composeRule.onNodeWithText(text(R.string.keep_for_later)).performClick()
        await { exits == 1 }
        assertEquals(listOf(library[0].key), vm.pending)
    }

    @Test
    fun aFinishedDeckShowsCompletionAndAReopenedOneOffersStartOver() {
        val harness = SessionHarness(scope, library.take(1), temp.newFolder()).also { h = it }
        val first = harness.session().also { sessions += it }
        var vm by mutableStateOf(first)
        composeRule.setContent { TidyTheme { SwipeSession(vm, harness.media, loader, onExit = { exits++ }) } }
        await { first.upcoming != null && first.settings.value != null }
        first.act { decide(top, DeckAction.Keep) }
        shown(text(R.string.session_complete))
        val second = harness.session().also { sessions += it }
        composeRule.runOnIdle { vm = second }
        await { second.upcoming != null }
        composeRule.onNodeWithText(text(R.string.start_over)).performScrollTo().performClick()
        composeRule.onNodeWithText(text(R.string.start_this_deck_over)).assertIsDisplayed()
        composeRule.onAllNodes(hasText(text(R.string.start_over)))[1].performClick()
        await { second.upcoming?.size == 1 }
        composeRule.onNodeWithText(text(R.string.n_of_n, 1, 1)).assertIsDisplayed()
    }

    @Test
    fun theAlbumPickerFilesTheCardAndDismissKeepsItOnTop() {
        val vm = open(library.take(2) + mediaItem(7, relativePath = "Pictures/Trips/", dateTakenMs = 1))
        vm.act { decide(top, DeckAction.Album) }
        await { composeRule.onAllNodes(hasText("Trips")).fetchSemanticsNodes().isNotEmpty() }
        composeRule.onNodeWithText("Trips").performClick()
        await { vm.passed == 1 }
        vm.act { decide(top, DeckAction.Album) }
        composeRule.runOnIdle { vm.dismissAlbum() }
        composeRule.waitForIdle()
        assertEquals(library[1].key, vm.top.key)
    }

    @Test
    fun theErrorBannerButtonsWork() {
        var retries = 0
        var closes = 0
        composeRule.setContent {
            TidyTheme {
                SessionScaffold(1, 0, 2, {}, {}, "Disk full", onRetry = { retries++ }, onDismissError = { closes++ }, snackbar = remember { SnackbarHostState() }) {}
            }
        }
        composeRule.onNodeWithText(text(R.string.try_again)).performClick()
        composeRule.onNodeWithText(text(R.string.close)).performClick()
        composeRule.runOnIdle { assertEquals(1 to 1, retries to closes) }
    }
}
