package com.sakshammittal.tidybyte.feature.swipe.completion

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sakshammittal.tidybyte.R
import com.sakshammittal.tidybyte.core.designsystem.theme.Appearance
import com.sakshammittal.tidybyte.core.designsystem.theme.TidyTheme
import com.sakshammittal.tidybyte.core.media.api.MediaItem
import com.sakshammittal.tidybyte.core.media.api.MediaMutations
import com.sakshammittal.tidybyte.core.media.api.MutationResult
import com.sakshammittal.tidybyte.core.media.api.SwipeFilter
import com.sakshammittal.tidybyte.core.media.delete.CleanupDeleteFlow
import com.sakshammittal.tidybyte.core.platform.Formatters
import com.sakshammittal.tidybyte.fakes.FakeMediaMutations.Call
import com.sakshammittal.tidybyte.fakes.FakeThumbnailLoader
import com.sakshammittal.tidybyte.fakes.mediaItem
import com.sakshammittal.tidybyte.feature.swipe.deck.DeckAction
import com.sakshammittal.tidybyte.feature.swipe.session.SessionHarness
import com.sakshammittal.tidybyte.feature.swipe.session.SessionScaffold
import com.sakshammittal.tidybyte.feature.swipe.session.SessionStats
import com.sakshammittal.tidybyte.feature.swipe.session.SwipeSession
import com.sakshammittal.tidybyte.feature.swipe.session.SwipeSessionViewModel
import com.sakshammittal.tidybyte.feature.swipe.session.awaitMain
import com.sakshammittal.tidybyte.feature.swipe.session.top
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * AND-18: the completion screen and the Review Marked Items grid, rendered in light, dark, Arabic and 200 % font, then
 * driven on a real ViewModel. With `TIDY_SCREENSHOTS=/abs/dir` it also writes PNGs for a visual check.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [30], qualifiers = "w412dp-h915dp-xhdpi")
class CompletionScreenTest {
    @get:Rule val composeRule = createAndroidComposeRule<ComponentActivity>()
    @get:Rule val temp = TemporaryFolder()

    private val outDir: File? = System.getenv("TIDY_SCREENSHOTS")?.let(::File)?.also { it.mkdirs() }
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val library = (1L..3L).map { mediaItem(it, dateTakenMs = (10 - it) * 1000, sizeBytes = it * 2_000_000) }
    private val scope = CoroutineScope(SupervisorJob())
    private val sessions = mutableListOf<SwipeSessionViewModel>()
    private var h: SessionHarness? = null
    private var exits = 0
    private var cleanups = 0
    private val loader = FakeThumbnailLoader(thumbnail = { Bitmap.createBitmap(40, 30, Bitmap.Config.ARGB_8888).apply { eraseColor(0xFF8A5A3E.toInt()) }.asImageBitmap() })

    @After fun tearDown() {
        sessions.forEach { it.viewModelScope.cancel() }
        scope.cancel()
        h?.close()
    }

    private fun text(id: Int, vararg args: Any) = context.getString(id, *args)
    private fun plural(id: Int, count: Int, vararg args: Any) = context.resources.getQuantityString(id, count, count, *args)
    private fun size(bytes: Long) = Formatters.fileSize(context, bytes)
    private fun shown(text: String) = composeRule.onNodeWithText(text).performScrollTo().assertIsDisplayed()
    private fun absent(text: String) = assertTrue(text, composeRule.onAllNodes(hasText(text)).fetchSemanticsNodes().isEmpty())

    private fun save(name: String) {
        val dir = outDir ?: return
        composeRule.waitForIdle()
        val bitmap = composeRule.onRoot().captureToImage().asAndroidBitmap()
        File(dir, "completion_$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    // Every state, rendered

    private fun renderStates(name: String, appearance: Appearance) {
        var state by mutableIntStateOf(0)
        composeRule.setContent {
            TidyTheme(appearance) {
                SessionScaffold(
                    0, 0, marked = if (state == 0) 3 else 0, onReview = null, onExit = null, error = "Disk full".takeIf { state == 0 },
                    onRetry = {}, onDismissError = {}, snackbar = remember { SnackbarHostState() },
                ) {
                    when (state) {
                        0 -> SessionCompletion(
                            3, library, loader, listOf("Pictures/Trips/", "Pictures/Trips/"), SessionStats(kept = 4, filed = 2, skipped = 1),
                            cardsRemain = true, busy = false, {}, {}, {}, {}, {}, {},
                        )
                        1 -> SessionCompletion(0, emptyList(), loader, emptyList(), SessionStats(kept = 4, skipped = 1), cardsRemain = true, busy = false, {}, {}, {}, {}, {}, {})
                        2 -> SessionCompletion(
                            0, emptyList(), loader, emptyList(), SessionStats(kept = 4, filed = 2, skipped = 1, deleted = 3, deletedBytes = 12_000_000),
                            cardsRemain = false, busy = false, {}, {}, {}, {}, {}, {},
                        )
                        else -> MarkedItemsReviewContent(library, loader, busy = false, onCancel = {}, onApply = {}, onDelete = {})
                    }
                }
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText(text(R.string.deletion_error)).assertIsDisplayed()
        save("${name}_review_top")
        shown(text(R.string.review_changes))
        shown(text(R.string.x_marked_for_deletion_x, plural(R.plurals.n_item, 3), size(12_000_000)))
        composeRule.onNodeWithContentDescription(text(R.string.review_marked_items)).performScrollTo().assertIsDisplayed()
        shown(plural(R.plurals.delete_n_item, 3))
        shown(text(R.string.keep_all_items))
        shown(text(R.string.platform_deleted_items_go_to_recently_deleted_in_photos_for_30_days))
        shown(plural(R.plurals.swipe_n_items_to_move, 2))
        shown(text(R.string.swipe_moves_into, "Trips"))
        shown(text(R.string.marked_for_deletion))
        shown(text(R.string.resume_session))
        shown(text(R.string.start_another_session))
        shown(text(R.string.go_to_cleanup_tools))
        absent(text(R.string.share_tidybyte))
        save("${name}_review")

        composeRule.runOnIdle { state = 1 }
        shown(text(R.string.session_ended))
        shown(text(R.string.deleted))
        shown(plural(R.plurals.n_item, 4))
        shown(text(R.string.resume_session))
        absent(text(R.string.share_tidybyte))
        save("${name}_ended")

        composeRule.runOnIdle { state = 2 }
        shown(text(R.string.session_complete))
        shown(text(R.string.platform_moved_to_recently_deleted))
        shown(size(12_000_000))
        shown(text(R.string.share_tidybyte))
        absent(text(R.string.resume_session))
        save("${name}_complete")

        composeRule.runOnIdle { state = 3 }
        composeRule.onNodeWithText(text(R.string.review_marked_items)).assertIsDisplayed()
        composeRule.onNodeWithText(plural(R.plurals.n_items_x, 3, size(12_000_000))).assertIsDisplayed()
        composeRule.onNodeWithText(text(R.string.deselect_all)).assertIsDisplayed()
        composeRule.onNodeWithText(plural(R.plurals.delete_n_item, 3)).assertIsDisplayed()
        save("${name}_grid")
    }

    @Test fun statesLight() = renderStates("light", Appearance.Light)

    @Test fun statesDark() = renderStates("dark", Appearance.Dark)

    @Test @Config(qualifiers = "+ar") fun statesArabic() = renderStates("ar", Appearance.System)

    @Test @Config(fontScale = 2f) fun statesLargeFont() = renderStates("font200", Appearance.Light)

    // The stateless controls

    @Test
    fun eachButtonCallsItsAction() {
        val calls = mutableListOf<String>()
        composeRule.setContent {
            TidyTheme {
                SessionCompletion(
                    2, library.take(2), loader, emptyList(), SessionStats(), cardsRemain = true, busy = false,
                    onReview = { calls += "review" }, onDelete = { calls += "delete" }, onKeepAll = { calls += "keepAll" },
                    onResume = { calls += "resume" }, onStartAnother = { calls += "another" }, onCleanup = { calls += "cleanup" },
                )
            }
        }
        composeRule.onNodeWithContentDescription(text(R.string.review_marked_items)).performScrollTo().performClick()
        composeRule.onNodeWithText(text(R.string.review_marked_items)).performScrollTo().performClick()
        composeRule.onNodeWithText(plural(R.plurals.delete_n_item, 2)).performScrollTo().performClick()
        composeRule.onNodeWithText(text(R.string.keep_all_items)).performScrollTo().performClick()
        composeRule.onNodeWithText(text(R.string.resume_session)).performScrollTo().performClick()
        composeRule.onNodeWithText(text(R.string.start_another_session)).performScrollTo().performClick()
        composeRule.onNodeWithText(text(R.string.go_to_cleanup_tools)).performScrollTo().performClick()
        composeRule.runOnIdle { assertEquals(listOf("review", "review", "delete", "keepAll", "resume", "another", "cleanup"), calls) }
    }

    @Test
    fun shareOpensAPlainTextChooserWithTheStoreLink() {
        composeRule.setContent {
            TidyTheme {
                SessionCompletion(0, emptyList(), loader, emptyList(), SessionStats(deleted = 2, deletedBytes = 5_000_000), false, false, {}, {}, {}, {}, {}, {})
            }
        }
        composeRule.onNodeWithText(text(R.string.share_tidybyte)).performScrollTo().performClick()
        val chooser = shadowOf(composeRule.activity).nextStartedActivity
        assertEquals(Intent.ACTION_CHOOSER, chooser.action)
        @Suppress("DEPRECATION")
        val send = chooser.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)!!
        assertEquals(Intent.ACTION_SEND, send.action)
        assertEquals("text/plain", send.type)
        val message = send.getStringExtra(Intent.EXTRA_TEXT)!!
        assertTrue(message, message.contains(plural(R.plurals.cleared_n_item_x, 2, size(5_000_000))))
        assertTrue(message, message.endsWith("https://play.google.com/store/apps/details?id=${context.packageName}"))
    }

    @Test
    fun theGridUnchecksAndAppliesSelectsAllAndKeepsAll() {
        val applied = mutableListOf<Set<String>>()
        val deleted = mutableListOf<Set<String>>()
        var cancels = 0
        composeRule.setContent {
            TidyTheme { MarkedItemsReviewContent(library, loader, false, onCancel = { cancels++ }, onApply = { applied += it }, onDelete = { deleted += it }) }
        }
        val cells = composeRule.onAllNodesWithContentDescription(text(R.string.photo))
        cells[0].performClick()
        composeRule.onNodeWithText(plural(R.plurals.n_selected_x, 2, size(10_000_000))).assertIsDisplayed()
        composeRule.onNodeWithText(text(R.string.done)).performClick()
        composeRule.onNodeWithText(plural(R.plurals.delete_n_item, 2)).performClick()
        composeRule.onNodeWithText(text(R.string.select_all)).performClick()
        composeRule.onNodeWithText(text(R.string.deselect_all)).performClick()
        composeRule.onNodeWithText(text(R.string.keep_all_items)).performClick()
        composeRule.onNodeWithContentDescription(text(R.string.cancel)).performClick()
        composeRule.runOnIdle {
            assertEquals(listOf(setOf(library[0].key), library.map { it.key }.toSet()), applied)
            assertEquals(listOf(setOf(library[0].key)), deleted)
            assertEquals(1, cancels)
        }
    }

    // On a real ViewModel

    private fun open(mutations: (SessionHarness) -> MediaMutations? = { null }, items: List<MediaItem> = library): SwipeSessionViewModel {
        val harness = SessionHarness(scope, items, temp.newFolder()).also { h = it }
        val custom = mutations(harness)
        val vm = if (custom == null) {
            harness.session()
        } else {
            SwipeSessionViewModel(
                SavedStateHandle(), SwipeFilter.AllMedia, "allMedia", harness.media, harness.deck, harness.moves, custom,
                CleanupDeleteFlow(harness.media, harness.access, custom, harness.ledger), harness.access, harness.preferences, scope,
            )
        }.also { sessions += it }
        composeRule.setContent {
            TidyTheme { SwipeSession(vm, harness.media, loader, onExit = { exits++ }, onOpenCleanup = { cleanups++ }) }
        }
        composeRule.awaitMain { vm.upcoming != null && vm.settings.value != null }
        return vm
    }

    private fun SwipeSessionViewModel.act(block: SwipeSessionViewModel.() -> Unit) {
        composeRule.runOnIdle { block() }
        var written = false
        scope.launch(Dispatchers.Main) {
            idle()
            written = true
        }
        composeRule.awaitMain { written }
    }

    @Test
    fun theTrashCountGridKeepsTheUncheckedAndDeletesTheRest() {
        val vm = open()
        vm.act { decide(top, DeckAction.Delete) }
        vm.act { decide(top, DeckAction.Delete) }
        composeRule.onNodeWithContentDescription(text(R.string.review_marked_items), substring = true).performClick()
        composeRule.awaitMain { composeRule.onAllNodesWithContentDescription(text(R.string.photo)).fetchSemanticsNodes().size == 2 }
        composeRule.onAllNodesWithContentDescription(text(R.string.photo))[0].performClick()
        composeRule.onNodeWithText(plural(R.plurals.delete_n_item, 1)).performClick()
        composeRule.awaitMain { vm.pending.isEmpty() && !vm.committing }
        assertEquals(Call.Trash(setOf(library[1].key)), h!!.mutations.calls.first())
        assertEquals(0, exits)
    }

    @Test
    fun marksReadTheirFilesOnlyOnceTheGridOpens() {
        val vm = open()
        h!!.media.itemReads.clear()
        vm.act { decide(top, DeckAction.Delete) }
        vm.act { decide(top, DeckAction.Delete) }
        composeRule.waitForIdle()
        assertTrue(h!!.media.itemReads.isEmpty())
        composeRule.onNodeWithContentDescription(text(R.string.review_marked_items), substring = true).performClick()
        composeRule.awaitMain { composeRule.onAllNodesWithContentDescription(text(R.string.photo)).fetchSemanticsNodes().size == 2 }
        assertEquals(listOf(library.take(2).map { it.key }.toSet()), h!!.media.itemReads)
    }

    @Test
    fun aFinishedSessionRecordsOneSuccessfulAction() {
        val vm = open(items = library.take(1))
        vm.act { decide(top, DeckAction.Keep) }
        shown(text(R.string.session_complete))
        // The ViewModel's own settings flow: a blocking DataStore read on the main thread can deadlock.
        composeRule.awaitMain { vm.settings.value?.successfulActionCount == 1 }
        composeRule.runOnIdle { vm.completionShown() }
        vm.act {}
        assertEquals(1, vm.settings.value?.successfulActionCount)
    }

    @Test
    fun theMovesBlockListsTheFolderAndTheExitsLeave() {
        val vm = open(items = library.take(1))
        vm.act { decide(top, DeckAction.Album) }
        vm.act { pickAlbum("Pictures/Trips/") }
        composeRule.awaitMain { composeRule.onAllNodes(hasText(text(R.string.swipe_moves_into, "Trips"))).fetchSemanticsNodes().isNotEmpty() }
        shown(plural(R.plurals.swipe_n_items_to_move, 1))
        composeRule.onNodeWithText(text(R.string.go_to_cleanup_tools)).performScrollTo().performClick()
        composeRule.awaitMain { cleanups == 1 }
        assertEquals(Call.ApplyMoves(vm.sessionId), h!!.mutations.calls.last())
    }

    @Test
    fun theErrorBannerRetryRunsTheDeleteAgain() {
        var fail = true
        val vm = open(items = library.take(1), mutations = { harness ->
            object : MediaMutations by harness.mutations {
                override suspend fun trash(items: Collection<MediaItem>): MutationResult {
                    if (!fail) return harness.mutations.trash(items)
                    fail = false
                    return MutationResult(items.map { it.key }.toSet(), emptySet(), declined = false, error = IllegalStateException("Disk full"))
                }
            }
        })
        vm.act { decide(top, DeckAction.Delete) }
        composeRule.onNodeWithText(plural(R.plurals.delete_n_item, 1)).performScrollTo().performClick()
        composeRule.awaitMain { vm.deletionError != null }
        composeRule.onNodeWithText(text(R.string.deletion_error)).assertIsDisplayed()
        composeRule.onNodeWithText(text(R.string.try_again)).performClick()
        composeRule.awaitMain { vm.pending.isEmpty() && !vm.committing }
        assertEquals(listOf(Call.Trash(setOf(library[0].key))), h!!.mutations.calls.filterIsInstance<Call.Trash>())
        shown(text(R.string.session_complete))
        shown(text(R.string.share_tidybyte))
    }

    @Test
    fun keepAllAfterAnErrorHidesTheErrorBanner() {
        val vm = open(items = library.take(1), mutations = { harness ->
            object : MediaMutations by harness.mutations {
                override suspend fun trash(items: Collection<MediaItem>) =
                    MutationResult(items.map { it.key }.toSet(), emptySet(), declined = false, error = IllegalStateException("Disk full"))
            }
        })
        vm.act { decide(top, DeckAction.Delete) }
        composeRule.onNodeWithText(plural(R.plurals.delete_n_item, 1)).performScrollTo().performClick()
        composeRule.awaitMain { vm.deletionError != null && !vm.committing }
        composeRule.onNodeWithText(text(R.string.deletion_error)).assertIsDisplayed()
        composeRule.onNodeWithText(text(R.string.keep_all_items)).performScrollTo().performClick()
        composeRule.awaitMain { vm.pending.isEmpty() }
        absent(text(R.string.deletion_error))
    }
}
