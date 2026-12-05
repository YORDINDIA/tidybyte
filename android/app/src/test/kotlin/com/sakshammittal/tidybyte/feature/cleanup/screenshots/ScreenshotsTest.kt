package com.sakshammittal.tidybyte.feature.cleanup.screenshots

import android.content.Context
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.LayoutDirection
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sakshammittal.tidybyte.R
import com.sakshammittal.tidybyte.app.navigation.Route
import com.sakshammittal.tidybyte.core.data.api.CleanupKind
import com.sakshammittal.tidybyte.core.data.api.LedgerEvent
import com.sakshammittal.tidybyte.core.designsystem.theme.Appearance
import com.sakshammittal.tidybyte.core.designsystem.theme.TidyTheme
import com.sakshammittal.tidybyte.core.media.api.MediaItem
import com.sakshammittal.tidybyte.core.media.api.MediaQuery
import com.sakshammittal.tidybyte.core.media.api.MediaRepository
import com.sakshammittal.tidybyte.core.media.api.SwipeFilter
import com.sakshammittal.tidybyte.core.platform.Formatters
import com.sakshammittal.tidybyte.fakes.FakeMediaMutations
import com.sakshammittal.tidybyte.fakes.FakeThumbnailLoader
import com.sakshammittal.tidybyte.fakes.mediaItem
import com.sakshammittal.tidybyte.feature.cleanup.common.ItemSort
import com.sakshammittal.tidybyte.feature.cleanup.common.ToolFixture
import com.sakshammittal.tidybyte.feature.cleanup.common.afterProcessDeath
import com.sakshammittal.tidybyte.feature.cleanup.common.confirmDelete
import com.sakshammittal.tidybyte.feature.cleanup.common.idleMain
import java.io.IOException
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** AND-29 (PRD §3.2): the screenshot rule, the three sorts, Select All, the delete path and Review with Swipe. */
@RunWith(AndroidJUnit4::class)
class ScreenshotsTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val pixel = mediaItem(1, "Screenshot_20260101-101010.png", "Pictures/Screenshots/", "image/png", 2_000_000, 1_000)
    private val samsung = mediaItem(2, "IMG_2.jpg", "DCIM/Screenshots/", sizeBytes = 3_000_000, dateTakenMs = 3_000)
    private val named = mediaItem(3, "Screenshot_3.png", "Download/", "image/png", 1_000_000, 2_000)
    private val camera = mediaItem(4, sizeBytes = 9_000_000)
    private val video = mediaItem(5, "rec.mp4", "Pictures/Screenshots/", "video/mp4", 8_000_000)
    private val fixture = ToolFixture(listOf(pixel, samsung, named, camera, video))
    private var reviews = mutableListOf<Route.SwipeSession>()

    @After
    fun tearDown() = fixture.close()

    private fun model(handle: SavedStateHandle = SavedStateHandle()) =
        ScreenshotsViewModel(handle, fixture.media, fixture.flow, fixture.appScope).also { idleMain() }

    private fun keys(model: ScreenshotsViewModel): List<Long> {
        idleMain()
        return model.visible.value.orEmpty().map { it.id }
    }

    @Test
    fun queryRuleFindsScreenshotImagesOnly() {
        assertEquals(listOf(2L, 3L, 1L), keys(model()))
    }

    @Test
    fun sortsAreNewestOldestLargest() {
        val model = model()
        assertEquals(listOf(ItemSort.Newest, ItemSort.Oldest, ItemSort.Largest), ScreenshotSorts)
        model.setSort(ItemSort.Oldest)
        assertEquals(listOf(1L, 3L, 2L), keys(model))
        model.setSort(ItemSort.Largest)
        assertEquals(listOf(2L, 1L, 3L), keys(model))
    }

    @Test
    fun selectAllMarksEveryRowAndDeselectAllClearsThem() {
        val model = model()
        model.selectAll(model.visible.value!!)
        assertEquals(setOf(pixel.key, samsung.key, named.key), model.selection.value.keys)
        model.deselectAll(model.visible.value!!)
        assertEquals(emptySet<String>(), model.selection.value.keys)
    }

    /** SAFE-07: 3 asked, 2 trashed. The ledger credits the 2 under the Screenshots kind; the third stays marked. */
    @Test
    fun safe07_ledgerCreditsOnlyTrashedKeysUnderTheScreenshotsKind() {
        fixture.mutations.affected = { it - named.key }
        val model = model()
        model.selectAll(model.visible.value!!)
        model.confirmDelete(model.visible.value!!)
        assertEquals(listOf(FakeMediaMutations.Call.Trash(setOf(pixel.key, samsung.key, named.key))), fixture.mutations.calls)
        assertEquals(listOf(LedgerEvent(CleanupKind.Screenshots, 2, 5_000_000, 0)), fixture.ledgerRows)
        assertEquals(listOf(3L), keys(model))
        assertEquals(setOf(named.key), model.selection.value.keys)
    }

    /** SAFE-13: the marks and the sort come back after process death; marks of deleted items do not. */
    @Test
    fun safe13_marksAndSortSurviveProcessDeath() {
        val handle = SavedStateHandle()
        val first = model(handle)
        first.toggle(pixel)
        first.toggle(named)
        first.setSort(ItemSort.Largest)
        fixture.media.library -= named
        val second = model(afterProcessDeath(handle))
        assertEquals(setOf(pixel.key), second.selection.value.keys)
        assertEquals(ItemSort.Largest, second.sort.value)
    }

    @Test
    fun reviewInSwipeOpensTheScreenshotsDeck() {
        assertEquals(Route.SwipeSession(SwipeFilter.Screenshots, "screenshots"), ScreenshotsDeck)
        show()
        composeRule.onNodeWithText(context.getString(R.string.review_with_swipe)).performClick()
        composeRule.runOnIdle { assertEquals(listOf(ScreenshotsDeck), reviews) }
    }

    /** PRD §3.2: delete on a single item asks first, then trashes that item only (SAFE-03). */
    @Test
    fun longPressDeletesOneScreenshotAfterTheConfirm() {
        show()
        composeRule.onAllNodesWithContentDescription(context.getString(R.string.photo))[0].performTouchInput { longClick() }
        composeRule.onNodeWithText(context.getString(R.string.delete_2)).performClick()
        composeRule.onNode(isDialog()).assertIsDisplayed()
        composeRule.runOnIdle { assertEquals(emptyList<FakeMediaMutations.Call>(), fixture.mutations.calls) }
        composeRule.onNodeWithText(context.resources.getQuantityString(R.plurals.delete_n_item, 1, 1)).performClick()
        composeRule.waitUntil(5_000) { fixture.mutations.calls.isNotEmpty() }
        // Newest first: the Samsung screenshot is the first tile.
        assertEquals(listOf(FakeMediaMutations.Call.Trash(setOf(samsung.key))), fixture.mutations.calls)
        waitFor(context.resources.getQuantityString(R.plurals.cleanup_moved_n_items_to_trash, 1, 1))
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
    fun resultsRenderRightToLeft() = assertEquals(LayoutDirection.Rtl, assertResults(Appearance.System))

    @Test
    @Config(fontScale = 2f)
    fun resultsRenderAtFontScale2() {
        assertResults(Appearance.System)
    }

    @Test
    fun emptyLibraryShowsNothingFound() {
        fixture.media.library = listOf(camera)
        show()
        composeRule.onNodeWithText(context.getString(R.string.cleanup_nothing_found)).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.you_don_t_have_any_screenshots_in_your_library)).assertIsDisplayed()
    }

    /** A failed query shows the error and its message; Try Again runs the query again and shows the results. */
    @Test
    fun aFailedQueryShowsTheErrorAndTryAgainReloads() {
        var fail = true
        val media = object : MediaRepository by fixture.media {
            override suspend fun query(query: MediaQuery): List<MediaItem> {
                if (fail) throw IOException("Disk read failed")
                return fixture.media.query(query)
            }
        }
        show(media = media)
        composeRule.onNodeWithText(context.getString(R.string.something_went_wrong)).assertIsDisplayed()
        composeRule.onNodeWithText("Disk read failed").assertIsDisplayed()
        fail = false
        composeRule.onNodeWithText(context.getString(R.string.try_again)).performClick()
        waitFor(context.resources.getQuantityString(R.plurals.n_screenshots_x, 3, 3, Formatters.fileSize(context, 6_000_000)))
    }

    /** PRD §1.3: under partial access the banner shows over the results, and Add More Photos asks for more. */
    @Test
    fun partialAccessShowsTheBannerAndAddMorePhotosAsksForMore() {
        var asked = 0
        show(partialAccess = true, onSelectMore = { asked++ })
        composeRule.onNodeWithText(context.getString(R.string.limited_photo_access)).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.select_all)).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.add_more_photos)).performClick()
        composeRule.runOnIdle { assertEquals(1, asked) }
    }

    private fun assertResults(appearance: Appearance): LayoutDirection {
        val direction = show(appearance)
        val size = Formatters.fileSize(context, 6_000_000)
        composeRule.onNodeWithText(context.resources.getQuantityString(R.plurals.n_screenshots_x, 3, 3, size)).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.select_all)).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.review_with_swipe)).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.sort)).assertIsDisplayed()
        return direction
    }

    private fun show(
        appearance: Appearance = Appearance.System,
        media: MediaRepository = fixture.media,
        partialAccess: Boolean = false,
        onSelectMore: () -> Unit = {},
    ): LayoutDirection {
        lateinit var direction: LayoutDirection
        composeRule.setContent {
            TidyTheme(appearance) {
                direction = LocalLayoutDirection.current
                ScreenshotsScreen(
                    media,
                    fixture.flow,
                    FakeThumbnailLoader(),
                    fixture.appScope,
                    onBack = {},
                    onReviewInSwipe = { reviews += it },
                    partialAccess = partialAccess,
                    onSelectMore = onSelectMore,
                )
            }
        }
        composeRule.waitForIdle()
        return direction
    }

    private fun waitFor(text: String) = composeRule.waitUntil(5_000) {
        composeRule.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty()
    }
}
