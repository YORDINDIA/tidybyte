package com.sakshammittal.tidybyte.feature.cleanup.largefiles

import android.app.Application
import android.content.Intent
import android.net.Uri
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performCustomAccessibilityActionWithLabel
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.unit.LayoutDirection
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sakshammittal.tidybyte.R
import com.sakshammittal.tidybyte.core.data.api.CleanupKind
import com.sakshammittal.tidybyte.core.data.api.LedgerEvent
import com.sakshammittal.tidybyte.core.data.prefs.PrefKeys
import com.sakshammittal.tidybyte.core.data.prefs.Preferences
import com.sakshammittal.tidybyte.core.designsystem.component.LocalMediaChangesEnabled
import com.sakshammittal.tidybyte.core.designsystem.theme.Appearance
import com.sakshammittal.tidybyte.core.designsystem.theme.TidyTheme
import com.sakshammittal.tidybyte.core.platform.Formatters
import com.sakshammittal.tidybyte.fakes.FakeMediaMutations
import com.sakshammittal.tidybyte.fakes.FakeThumbnailLoader
import com.sakshammittal.tidybyte.fakes.mediaItem
import com.sakshammittal.tidybyte.fakes.testPreferences
import com.sakshammittal.tidybyte.feature.cleanup.common.ItemSort
import com.sakshammittal.tidybyte.feature.cleanup.common.MediaFilter
import com.sakshammittal.tidybyte.feature.cleanup.common.ToolFixture
import com.sakshammittal.tidybyte.feature.cleanup.common.confirmDelete
import com.sakshammittal.tidybyte.feature.cleanup.common.idleMain
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** AND-26 (PRD §3.1): the threshold, SAFE-19, filter and sort, selection, delete, share. Tracker items in brackets. */
@RunWith(AndroidJUnit4::class)
class LargeFilesTest {
    @get:Rule
    val composeRule = createComposeRule()

    @get:Rule
    val tmp = TemporaryFolder()

    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val bigVideo = mediaItem(1, "VID_1.mp4", mimeType = "video/mp4", sizeBytes = 300_000_000, dateTakenMs = 1_000)
        .copy(durationMs = 20_000)
    private val longVideo = mediaItem(2, "VID_2.mp4", mimeType = "video/mp4", sizeBytes = 50_000_000, dateTakenMs = 3_000)
        .copy(durationMs = 90_000)
    private val raw = mediaItem(3, "RAW_3.dng", mimeType = "image/x-adobe-dng", sizeBytes = 25_000_000, dateTakenMs = 2_000)
    private val screenshot = mediaItem(4, "Screenshot_4.png", "Pictures/Screenshots/", "image/png", 12_000_000, 4_000)
    private val small = mediaItem(5, sizeBytes = 2_000_000)
    private val unknown = mediaItem(6, "VID_6.mp4", mimeType = "video/mp4", sizeBytes = 0)
    private val mid = mediaItem(7, "VID_7.mp4", mimeType = "video/mp4", sizeBytes = 7_000_000)
    private val fixture = ToolFixture(listOf(bigVideo, longVideo, raw, screenshot, small, unknown, mid))
    private val prefsScope = CoroutineScope(Dispatchers.IO + Job())
    private val preferences: Preferences by lazy { testPreferences(tmp.root, prefsScope) }

    @After
    fun tearDown() {
        fixture.close()
        prefsScope.cancel()
    }

    private fun model(handle: SavedStateHandle = SavedStateHandle()) =
        LargeFilesViewModel(handle, fixture.media, fixture.flow, fixture.appScope, preferences).also { model ->
            until { model.visible.value != null }
        }

    private fun ids(model: LargeFilesViewModel): List<Long> {
        idleMain()
        return model.visible.value.orEmpty().map { it.id }
    }

    /** The DataStore answers on IO; the ViewModel takes it on the main looper. */
    private fun until(check: () -> Boolean) {
        val end = System.currentTimeMillis() + 5_000
        while (!check()) {
            check(System.currentTimeMillis() < end) { "Timed out" }
            idleMain()
            Thread.sleep(5)
        }
    }

    @Test
    fun defaultThresholdListsFilesOver10MbLargestFirst() {
        assertEquals(listOf(1L, 2L, 3L, 4L), ids(model()))
    }

    /** SAFE-19 [LF-10]: an unknown size is never listed as large, and the screen says how many were left out. */
    @Test
    fun safe19_unknownSizeIsExcludedAndCounted() {
        val model = model()
        assertTrue(unknown.id !in ids(model))
        assertEquals(1, model.unknownSizes.value)
        show()
        val note = hasText(context.resources.getQuantityString(R.plurals.n_items_with_unknown_size_are_not_listed, 1, 1))
        composeRule.onNode(hasScrollToNodeAction()).performScrollToNode(note)
        composeRule.onNode(note).assertIsDisplayed()
    }

    @Test
    fun filterAndEverySort() {
        val model = model()
        model.setFilter(MediaFilter.Photos)
        assertEquals(listOf(3L, 4L), ids(model))
        model.setFilter(MediaFilter.Videos)
        assertEquals(listOf(1L, 2L), ids(model))
        model.setFilter(MediaFilter.All)
        model.setSort(ItemSort.Newest)
        assertEquals(listOf(4L, 2L, 3L, 1L), ids(model))
        model.setSort(ItemSort.Oldest)
        assertEquals(listOf(1L, 3L, 2L, 4L), ids(model))
        model.setSort(ItemSort.Filename)
        assertEquals(listOf(3L, 4L, 1L, 2L), ids(model))
        model.setSort(ItemSort.Longest)
        assertEquals(listOf(2L, 1L, 3L, 4L), ids(model))
    }

    /** [LF-07]: photos have no length, so the Photos filter turns Longest into Largest. */
    @Test
    fun photosFilterResetsLongestToLargest() {
        val model = model()
        model.setSort(ItemSort.Longest)
        model.setFilter(MediaFilter.Photos)
        assertEquals(ItemSort.Largest, model.sort.value)
    }

    /** [LF-06]: a new threshold in Preferences filters again with no new query. */
    @Test
    fun thresholdChangeFiltersAgainWithoutANewQuery() {
        val model = model()
        val queried = model.items.value
        runBlocking { preferences.set(PrefKeys.largeFileThresholdMB, 5.0) }
        until { 7L in ids(model) }
        assertEquals(listOf(1L, 2L, 3L, 4L, 7L), ids(model))
        assertSame(queried, model.items.value)
    }

    /** [LF-01, LF-02]: marks stay across a library change and a delete of another file. */
    @Test
    fun marksSurviveReloadAndAnotherDelete() {
        val model = model()
        model.toggle(bigVideo)
        model.toggle(raw)
        runBlocking { fixture.media.emitChange() }
        idleMain()
        assertEquals(setOf(bigVideo.key, raw.key), model.selection.value.keys)
        model.confirmDelete(listOf(longVideo))
        assertEquals(setOf(bigVideo.key, raw.key), model.selection.value.keys)
        assertEquals(listOf(1L, 3L, 4L), ids(model))
    }

    /** SAFE-07: credited keys only, under the Large Files kind. */
    @Test
    fun safe07_ledgerCreditsOnlyTrashedKeysUnderTheLargeFilesKind() {
        fixture.mutations.affected = { it - raw.key }
        val model = model()
        model.confirmDelete(listOf(bigVideo, raw))
        assertEquals(listOf(LedgerEvent(CleanupKind.LargeFiles, 1, 300_000_000, 0)), fixture.ledgerRows)
        assertEquals(listOf(2L, 3L, 4L), ids(model))
    }

    /** A mark hidden by the filter is kept but not deleted: only visible marks reach the delete bar. */
    @Test
    fun deleteBarActsOnVisibleMarksOnly() {
        show()
        composeRule.onNodeWithText(bigVideo.displayName).performClick()
        composeRule.onNodeWithText(raw.displayName).performClick()
        composeRule.onNodeWithText(context.getString(R.string.filter)).performClick()
        composeRule.onNodeWithText(context.getString(R.string.photos)).performClick()
        val bar = context.resources.getQuantityString(
            R.plurals.designsystem_delete_n_size, 1, 1, Formatters.fileSize(context, raw.sizeBytes),
        )
        composeRule.onNodeWithText(bar).performClick()
        composeRule.onNodeWithText(context.resources.getQuantityString(R.plurals.delete_n_item, 1, 1)).performClick()
        composeRule.waitUntil(5_000) { fixture.mutations.calls.isNotEmpty() }
        assertEquals(listOf(FakeMediaMutations.Call.Trash(setOf(raw.key))), fixture.mutations.calls)
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun deleteActionAsksThenTrashesOneFile() {
        show()
        composeRule.onNodeWithText(longVideo.displayName).performCustomAccessibilityActionWithLabel(context.getString(R.string.delete_2))
        composeRule.runOnIdle { assertEquals(emptyList<FakeMediaMutations.Call>(), fixture.mutations.calls) }
        composeRule.onNodeWithText(context.resources.getQuantityString(R.plurals.delete_n_item, 1, 1)).performClick()
        composeRule.waitUntil(5_000) { fixture.mutations.calls.isNotEmpty() }
        assertEquals(listOf(FakeMediaMutations.Call.Trash(setOf(longVideo.key))), fixture.mutations.calls)
    }

    @Test
    fun readOnlyModeBlocksDeleteByButtonSwipeAndAccessibilityAction() {
        show(canChangeMedia = false)
        val item = composeRule.onNodeWithText(bigVideo.displayName)
        item.performClick()
        composeRule.onNodeWithText(deleteBar(1, bigVideo.sizeBytes)).assertIsNotEnabled()
        val actions = item.fetchSemanticsNode().config.getOrNull(SemanticsActions.CustomActions).orEmpty()
        assertTrue(actions.none { it.label == context.getString(R.string.delete_2) })
        item.performTouchInput { swipeLeft() }
        composeRule.onNodeWithText(context.resources.getQuantityString(R.plurals.delete_n_item, 1, 1)).assertDoesNotExist()
        assertTrue(fixture.mutations.calls.isEmpty())
    }

    @Test
    fun swipeTowardTheStartAsksToDeleteTheFile() {
        show()
        composeRule.onNodeWithText(longVideo.displayName).performTouchInput { swipeLeft() }
        composeRule.onNodeWithText(context.resources.getQuantityString(R.plurals.delete_n_item, 1, 1)).assertIsDisplayed()
        composeRule.runOnIdle { assertEquals(emptyList<FakeMediaMutations.Call>(), fixture.mutations.calls) }
    }

    /** [LF-05]: the label states the minimum in the row format; the slider writes the setting when the drag ends. */
    @Test
    fun sliderShowsAndWritesTheThreshold() {
        show()
        composeRule.onNodeWithText(context.getString(R.string.min_size_x, Formatters.fileSize(context, 10_000_000)))
            .assertIsDisplayed()
        composeRule.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.SetProgress))
            .performSemanticsAction(SemanticsActions.SetProgress) { it(5f) }
        // DataStore runs the edit in the caller's context (main), so the wait must run the main looper.
        until { runBlocking { preferences.settings.first() }.largeFileThresholdMB == 5.0 }
        composeRule.waitForIdle()
        composeRule.onNodeWithText(context.getString(R.string.min_size_x, Formatters.fileSize(context, 5_000_000)))
            .assertIsDisplayed()
        composeRule.onNode(hasScrollToNodeAction()).performScrollToNode(hasText(mid.displayName))
    }

    /** Select All marks every listed file and the delete bar counts them; Deselect All clears the marks. */
    @Test
    fun selectAllAndDeselectAll() {
        show()
        composeRule.onNodeWithText(context.getString(R.string.select_all)).performClick()
        composeRule.onNodeWithText(deleteBar(4, 387_000_000)).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.deselect_all)).performClick()
        composeRule.onNodeWithText(context.getString(R.string.select_all)).assertIsDisplayed()
        composeRule.onNodeWithText(deleteBar(0, 0)).assertDoesNotExist()
    }

    /** PRD §3.1: the slider moves in 5 MB steps, so a drag to 13 MB writes 15. */
    @Test
    fun sliderSnapsToFiveMegabyteSteps() {
        show()
        composeRule.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.SetProgress))
            .performSemanticsAction(SemanticsActions.SetProgress) { it(13f) }
        until { runBlocking { preferences.settings.first() }.largeFileThresholdMB == 15.0 }
        composeRule.waitForIdle()
        composeRule.onNodeWithText(context.getString(R.string.min_size_x, Formatters.fileSize(context, 15_000_000)))
            .assertIsDisplayed()
    }

    @Test
    fun shareIntentSendsTheContentUrisWithReadGrant() {
        val chooser = shareIntent(listOf(bigVideo, longVideo))
        assertEquals(Intent.ACTION_CHOOSER, chooser.action)
        @Suppress("DEPRECATION")
        val send = chooser.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
        assertNotNull(send)
        send!!
        assertEquals(Intent.ACTION_SEND_MULTIPLE, send.action)
        assertEquals("video/mp4", send.type)
        @Suppress("DEPRECATION")
        assertEquals(listOf(bigVideo.uri, longVideo.uri), send.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM))
        assertTrue(send.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
        assertEquals(listOf(bigVideo.uri, longVideo.uri), (0 until send.clipData!!.itemCount).map { send.clipData!!.getItemAt(it).uri })
        assertEquals("*/*", shareIntent(listOf(bigVideo, raw)).inner().type)
        assertEquals("image/*", shareIntent(listOf(raw, screenshot)).inner().type)
    }

    @Test
    fun shareButtonStartsTheChooserForTheMarkedFiles() {
        show()
        composeRule.onNodeWithText(raw.displayName).performClick()
        composeRule.onNodeWithContentDescription(context.getString(R.string.share_selected)).performClick()
        val started = shadowOf(context).nextStartedActivity
        assertEquals(Intent.ACTION_CHOOSER, started.action)
        @Suppress("DEPRECATION")
        assertEquals(listOf(raw.uri), started.inner().getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM))
    }

    @Test
    fun resultsRenderLight() {
        assertResults(Appearance.Light)
    }

    @Test
    fun resultsRenderDark() {
        assertResults(Appearance.Dark)
    }

    @Test
    @Config(qualifiers = "ar")
    fun resultsRenderRightToLeft() {
        assertEquals(LayoutDirection.Rtl, assertResults(Appearance.System))
    }

    @Test
    @Config(fontScale = 2f)
    fun resultsRenderAtFontScale2() {
        assertResults(Appearance.System)
    }

    /** The threshold hides every file: the screen stays on the list and says so, with the slider still there. */
    @Test
    fun nothingOverTheThresholdShowsTheInlineMessage() {
        fixture.media.library = listOf(small, unknown)
        show()
        composeRule.onNodeWithText(context.getString(R.string.no_files_larger_than_n_mb_lower_the_threshold_to_see_more, 10))
            .assertIsDisplayed()
    }

    private fun Intent.inner(): Intent {
        @Suppress("DEPRECATION")
        return getParcelableExtra(Intent.EXTRA_INTENT)!!
    }

    private fun assertResults(appearance: Appearance): LayoutDirection {
        val direction = show(appearance)
        val total = Formatters.fileSize(context, 387_000_000)
        composeRule.onNodeWithText(context.getString(R.string.min_size_x, Formatters.fileSize(context, 10_000_000)))
            .assertIsDisplayed()
        composeRule.onNodeWithText(context.resources.getQuantityString(R.plurals.n_files_x, 4, 4, total)).performScrollTo()
            .assertIsDisplayed()
        composeRule.onNodeWithText(bigVideo.displayName).performScrollTo().assertIsDisplayed()
        return direction
    }

    private fun deleteBar(count: Int, bytes: Long) =
        context.resources.getQuantityString(R.plurals.designsystem_delete_n_size, count, count, Formatters.fileSize(context, bytes))

    private fun show(appearance: Appearance = Appearance.System, canChangeMedia: Boolean = true): LayoutDirection {
        lateinit var direction: LayoutDirection
        composeRule.setContent {
            TidyTheme(appearance) {
                direction = LocalLayoutDirection.current
                CompositionLocalProvider(LocalMediaChangesEnabled provides canChangeMedia) {
                    LargeFilesScreen(fixture.media, fixture.flow, FakeThumbnailLoader(), preferences, fixture.appScope, onBack = {})
                }
            }
        }
        composeRule.waitUntil(5_000) {
            composeRule.onAllNodes(hasText(context.getString(R.string.min_size_x, Formatters.fileSize(context, 10_000_000))))
                .fetchSemanticsNodes().isNotEmpty()
        }
        return direction
    }
}
