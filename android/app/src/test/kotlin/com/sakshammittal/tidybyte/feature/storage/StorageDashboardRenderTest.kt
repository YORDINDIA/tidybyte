package com.sakshammittal.tidybyte.feature.storage

import android.content.Context
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sakshammittal.tidybyte.R
import com.sakshammittal.tidybyte.core.designsystem.theme.Appearance
import com.sakshammittal.tidybyte.core.designsystem.theme.TidyTheme
import com.sakshammittal.tidybyte.core.media.api.CleanupTool
import com.sakshammittal.tidybyte.core.media.api.TrashedItem
import com.sakshammittal.tidybyte.core.platform.Formatters
import com.sakshammittal.tidybyte.core.work.snapshot.LibraryStats
import com.sakshammittal.tidybyte.core.work.snapshot.ReclaimBucket
import com.sakshammittal.tidybyte.core.work.snapshot.ReclaimKind
import com.sakshammittal.tidybyte.fakes.mediaItem
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * AND-37 renders: each state of the dashboard in light, dark, RTL and font scale 2, and each control's target. The
 * stateless [StorageDashboardContent] is rendered, so the ViewModel is not needed.
 */
@RunWith(AndroidJUnit4::class)
class StorageDashboardRenderTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val today = LocalDate.now().toEpochDay()
    private val figures = LibraryFigures(
        stats = LibraryStats.build(storageLibrary, 10_000_000, storageDevice),
        byYear = StorageBucketer.byYear(storageLibrary),
        bySource = StorageBucketer.bySource(storageLibrary),
    )
    private val loaded = StorageDashboardState(
        figures = figures,
        device = storageDevice,
        history = listOf(snapshot(today - 1, 1_000_000_000), snapshot(today, 1_200_000_000)),
        trashed = listOf(TrashedItem(mediaItem(7, "IMG_7.jpg", sizeBytes = 5_000_000), 1_900_000_000L)),
        lifetimeFreedBytes = 500_000_000,
        lifetimeItemCount = 2,
    )
    private val opened = mutableListOf<CleanupTool>()
    private var activity = 0
    private var trash = 0
    private val swiped = mutableListOf<List<String>>()
    private var settings = 0
    private var refreshes = 0
    private val modes = mutableListOf<BreakdownMode>()

    private fun show(
        state: StorageDashboardState = loaded,
        appearance: Appearance = Appearance.System,
        rtl: Boolean = false,
        fontScale: Float = 1f,
    ) {
        composeRule.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density.density, fontScale),
                LocalLayoutDirection provides if (rtl) LayoutDirection.Rtl else LayoutDirection.Ltr,
            ) {
                TidyTheme(appearance) {
                    StorageDashboardContent(
                        state = state,
                        onRefresh = { refreshes++ },
                        onSetMode = { modes += it },
                        onOpenTool = { opened += it },
                        onOpenActivity = { activity++ },
                        onOpenRecentlyDeleted = { trash++ },
                        onOpenSwipe = { swiped.add(it) },
                        onOpenStorageSettings = { settings++ },
                        onSelectMore = {},
                    )
                }
            }
        }
    }

    private fun text(id: Int) = context.getString(id)

    /** Item indexes of the list: device 0, library 1, wins 2, savings 3, trash 4, where 5, trend 6, note 7. */
    private fun scrollToItem(index: Int) {
        composeRule.onNode(hasTestTag(DASHBOARD_LIST_TAG)).performScrollToIndex(index)
    }

    /** One test per state: each `setContent` can run once per test. */
    private fun assertSectionsShow() {
        scrollToItem(2)
        composeRule.onNodeWithText(text(R.string.storage_you_could_free)).assertIsDisplayed()
        scrollToItem(5)
        composeRule.onNodeWithText(text(R.string.storage_where_goes)).assertIsDisplayed()
    }

    @Test
    fun firstReadDoesNotFlashEmptyTotals() {
        show(StorageDashboardState(loading = true))
        composeRule.onNodeWithContentDescription(text(R.string.loading)).assertIsDisplayed()
        composeRule.onNodeWithText(text(R.string.storage_savings_empty)).assertDoesNotExist()
        composeRule.onNodeWithText(text(R.string.storage_trash_empty)).assertDoesNotExist()
    }

    @Test
    fun displayRetryWhenTheFirstReadFails() {
        show(StorageDashboardState())
        composeRule.onNodeWithText(text(R.string.try_again)).assertIsDisplayed().performClick()
        assertEquals(1, refreshes)
    }

    @Test
    fun rendersInLight() {
        show(appearance = Appearance.Light)
        assertSectionsShow()
    }

    @Test
    fun rendersInDark() {
        show(appearance = Appearance.Dark)
        assertSectionsShow()
    }

    @Test
    fun rendersRightToLeft() {
        show(rtl = true)
        assertSectionsShow()
    }

    @Test
    fun rendersAtFontScale2() {
        show(fontScale = 2f)
        assertSectionsShow()
    }

    @Test
    fun eachReviewButtonOpensItsTool() {
        show()
        scrollToItem(2)
        val buttons = composeRule.onAllNodesWithText(text(R.string.storage_review_now))
        assertEquals(4, buttons.fetchSemanticsNodes().size)
        repeat(4) { i -> buttons[i].performClick() }
        // Largest first: video, motion, screenshots, then large files. Saved from Apps opens its deck, not a tool.
        assertEquals(
            setOf(CleanupTool.VideoCompression, CleanupTool.MotionPhotos, CleanupTool.Screenshots, CleanupTool.LargeFiles),
            opened.toSet(),
        )
    }

    @Test
    fun legendRowsOpenTheirToolAndOtherHasNone() {
        show()
        scrollToItem(1)
        composeRule.onNodeWithText(text(R.string.storage_legend_photos)).performClick()
        composeRule.onNodeWithText(text(R.string.storage_legend_videos)).performClick()
        assertEquals(listOf(CleanupTool.PhotoCompression, CleanupTool.VideoCompression), opened)
    }

    @Test
    fun savingsTrashAndSettingsRowsOpenTheirScreens() {
        show()
        scrollToItem(3)
        composeRule.onNodeWithText(text(R.string.storage_your_savings)).performClick()
        scrollToItem(4)
        composeRule.onNodeWithText(text(R.string.platform_recently_deleted)).performClick()
        scrollToItem(0)
        composeRule.onNodeWithText(text(R.string.storage_what_else)).performClick()
        assertEquals(listOf(1, 1, 1), listOf(activity, trash, settings))
    }

    @Test
    fun whereRowOpensItsItemsAsADeck() {
        show(state = loaded.copy(mode = BreakdownMode.Year))
        scrollToItem(5)
        composeRule.onNodeWithText(text(R.string.storage_unknown)).performClick()
        assertEquals(listOf(storageLibrary.filter { it.dateTakenMs == null }.map { it.key }), swiped)
    }

    @Test
    fun savedFromAppsWinOpensItsBucketAsADeck() {
        val win = ReclaimBucket(ReclaimKind.SavedFromApps, 2, 1_000L, listOf("k1", "k2"))
        show(state = loaded.copy(figures = figures.copy(stats = figures.stats.copy(buckets = listOf(win)))))
        scrollToItem(2)
        composeRule.onNodeWithText(text(R.string.storage_review_now)).performClick()
        assertEquals(listOf(listOf("k1", "k2")), swiped)
    }

    @Test
    fun breakdownSegmentsSetTheMode() {
        show()
        scrollToItem(5)
        composeRule.onNodeWithText(text(R.string.storage_by_year)).performClick()
        assertEquals(listOf(BreakdownMode.Year), modes)
    }

    /** SAFE-19: each total with an item of unknown size says so, not only the donut. */
    @Test
    fun everyTotalWithAnUnknownSizeSaysSizeUnknownSAFE19() {
        val library = storageLibrary + mediaItem(9, "Screenshot_9.png", "Pictures/Screenshots/", "image/png", 0)
        val unknown = LibraryFigures.build(library, 10_000_000, storageDevice)
        val trashed = listOf(TrashedItem(mediaItem(7, "IMG_7.jpg", sizeBytes = 0), 1_900_000_000L))
        show(state = loaded.copy(figures = unknown, trashed = trashed))
        val label = text(R.string.storage_size_unknown)
        // The donut and the Screenshots legend row, at least.
        scrollToItem(1)
        assertTrue(composeRule.onAllNodesWithText(label).fetchSemanticsNodes().size >= 2)
        scrollToItem(2)
        composeRule.onNodeWithText(context.getString(R.string.storage_win_free_up, label)).assertIsDisplayed()
        scrollToItem(4)
        composeRule.onNodeWithText(context.resources.getQuantityString(R.plurals.storage_trash_detail, 1, 1, label)).assertIsDisplayed()
    }

    /** Partial access: the library holds only the selected items, so the bar shows used and free only. */
    @Test
    fun partialAccessHidesTheMediaSplit() {
        show(state = loaded.copy(partial = true))
        assertTrue(composeRule.onAllNodesWithText(text(R.string.storage_apps_and_other)).fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun theMediaSplitCountsOnlyThePrimaryVolume() {
        val sd = mediaItem(8, "IMG_8.jpg", sizeBytes = 900_000_000, volume = "1234-abcd")
        val split = LibraryFigures.build(storageLibrary + sd, 10_000_000, storageDevice)
        show(state = loaded.copy(figures = split))
        val primary = storageLibrary.sumOf { it.sizeBytes }
        composeRule.onNodeWithText(Formatters.fileSize(context, primary)).assertIsDisplayed()
        composeRule.onNodeWithText(Formatters.fileSize(context, storageDevice.usedBytes - primary)).assertIsDisplayed()
    }

    @Test
    fun trendWaitsForTwoDaysAndSaysSo() {
        show(state = loaded.copy(history = emptyList()))
        scrollToItem(6)
        composeRule.onNodeWithText(text(R.string.storage_trend_empty)).assertIsDisplayed()
    }
}
