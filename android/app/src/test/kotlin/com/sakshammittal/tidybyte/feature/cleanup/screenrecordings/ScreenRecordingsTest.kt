package com.sakshammittal.tidybyte.feature.cleanup.screenrecordings

import android.content.Context
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.LayoutDirection
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sakshammittal.tidybyte.R
import com.sakshammittal.tidybyte.core.data.api.CleanupKind
import com.sakshammittal.tidybyte.core.data.api.LedgerEvent
import com.sakshammittal.tidybyte.core.designsystem.theme.Appearance
import com.sakshammittal.tidybyte.core.designsystem.theme.TidyTheme
import com.sakshammittal.tidybyte.core.platform.Formatters
import com.sakshammittal.tidybyte.fakes.FakeMediaMutations
import com.sakshammittal.tidybyte.fakes.FakeThumbnailLoader
import com.sakshammittal.tidybyte.fakes.mediaItem
import com.sakshammittal.tidybyte.feature.cleanup.common.ItemSort
import com.sakshammittal.tidybyte.feature.cleanup.common.ToolFixture
import com.sakshammittal.tidybyte.feature.cleanup.common.confirmDelete
import com.sakshammittal.tidybyte.feature.cleanup.common.idleMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** AND-28 (PRD §3.2): the screen recording rule, the sorts (Largest first), Select All and the delete path. */
@RunWith(AndroidJUnit4::class)
class ScreenRecordingsTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val ios = mediaItem(1, "RPReplay_Final1690000000.MP4", "DCIM/Camera/", "video/mp4", 30_000_000, 1_000)
        .copy(durationMs = 5_000)
    private val pixel = mediaItem(2, "screen-20260101-101010.mp4", "Movies/", "video/mp4", 10_000_000, 3_000)
        .copy(durationMs = 60_000)
    private val samsung = mediaItem(3, "Clip_3.mp4", "DCIM/Screen recordings/", "video/mp4", 20_000_000, 2_000)
        .copy(durationMs = 30_000)
    private val photo = mediaItem(4, "Screen_recording_4.png", "Pictures/Screenshots/", "image/png")
    private val camera = mediaItem(5, "VID_5.mp4", "DCIM/Camera/", "video/mp4", 50_000_000)
    private val fixture = ToolFixture(listOf(ios, pixel, samsung, photo, camera))

    @After
    fun tearDown() = fixture.close()

    private fun model(handle: SavedStateHandle = SavedStateHandle()) =
        ScreenRecordingsViewModel(handle, fixture.media, fixture.flow, fixture.appScope).also { idleMain() }

    private fun ids(model: ScreenRecordingsViewModel): List<Long> {
        idleMain()
        return model.visible.value.orEmpty().map { it.id }
    }

    @Test
    fun queryRuleFindsRecordingVideosOnlyLargestFirst() {
        assertEquals(listOf(1L, 3L, 2L), ids(model()))
    }

    @Test
    fun everySortOrdersTheRecordings() {
        val model = model()
        assertEquals(ItemSort.entries, RecordingSorts)
        model.setSort(ItemSort.Newest)
        assertEquals(listOf(2L, 3L, 1L), ids(model))
        model.setSort(ItemSort.Oldest)
        assertEquals(listOf(1L, 3L, 2L), ids(model))
        model.setSort(ItemSort.Longest)
        assertEquals(listOf(2L, 3L, 1L), ids(model))
        model.setSort(ItemSort.Filename)
        assertEquals(listOf(3L, 1L, 2L), ids(model))
    }

    @Test
    fun selectAllMarksEveryRow() {
        val model = model()
        model.selectAll(model.visible.value!!)
        assertEquals(setOf(ios.key, pixel.key, samsung.key), model.selection.value.keys)
    }

    /** SAFE-07: the ledger credits only what the trash confirmed, under the Screen Recordings kind. */
    @Test
    fun safe07_ledgerCreditsOnlyTrashedKeysUnderTheRecordingsKind() {
        fixture.mutations.affected = { it - samsung.key }
        val model = model()
        model.selectAll(model.visible.value!!)
        model.confirmDelete(model.visible.value!!)
        assertEquals(listOf(LedgerEvent(CleanupKind.ScreenRecordings, 2, 40_000_000, 0)), fixture.ledgerRows)
        assertEquals(listOf(3L), ids(model))
    }

    /** The multi-select delete: Select All, the delete bar, then the confirm. Nothing is trashed before the confirm. */
    @Test
    fun selectAllThenDeleteBarTrashesEveryRecording() {
        show()
        composeRule.onNodeWithText(context.getString(R.string.select_all)).performClick()
        val bar = context.resources.getQuantityString(
            R.plurals.designsystem_delete_n_size, 3, 3, Formatters.fileSize(context, 60_000_000),
        )
        composeRule.onNodeWithText(bar).performClick()
        composeRule.runOnIdle { assertEquals(emptyList<FakeMediaMutations.Call>(), fixture.mutations.calls) }
        composeRule.onNodeWithText(context.resources.getQuantityString(R.plurals.delete_n_item, 3, 3)).performClick()
        composeRule.waitUntil(5_000) { fixture.mutations.calls.isNotEmpty() }
        assertEquals(listOf(FakeMediaMutations.Call.Trash(setOf(ios.key, pixel.key, samsung.key))), fixture.mutations.calls)
        assertEquals(listOf(LedgerEvent(CleanupKind.ScreenRecordings, 3, 60_000_000, 0)), fixture.ledgerRows)
    }

    @Test
    fun hasNoReviewWithSwipe() {
        show()
        assertEquals(0, composeRule.onAllNodesWithText(context.getString(R.string.review_with_swipe)).fetchSemanticsNodes().size)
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

    @Test
    fun noRecordingsShowsNothingFound() {
        fixture.media.library = listOf(photo, camera)
        show()
        composeRule.onNodeWithText(context.getString(R.string.cleanup_nothing_found)).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.no_screen_recordings_were_found)).assertIsDisplayed()
    }

    private fun assertResults(appearance: Appearance): LayoutDirection {
        val direction = show(appearance)
        val size = Formatters.fileSize(context, 60_000_000)
        composeRule.onNodeWithText(context.resources.getQuantityString(R.plurals.n_items_x, 3, 3, size)).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.select_all)).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.sort)).assertIsDisplayed()
        return direction
    }

    private fun show(appearance: Appearance = Appearance.System): LayoutDirection {
        lateinit var direction: LayoutDirection
        composeRule.setContent {
            TidyTheme(appearance) {
                direction = LocalLayoutDirection.current
                ScreenRecordingsScreen(fixture.media, fixture.flow, FakeThumbnailLoader(), fixture.appScope, onBack = {})
            }
        }
        composeRule.waitForIdle()
        return direction
    }
}
