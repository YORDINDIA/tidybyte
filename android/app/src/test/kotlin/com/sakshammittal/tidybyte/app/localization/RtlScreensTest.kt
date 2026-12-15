package com.sakshammittal.tidybyte.app.localization

import android.content.Context
import android.text.format.Formatter
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.swipe
import androidx.compose.ui.unit.LayoutDirection
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sakshammittal.tidybyte.R
import com.sakshammittal.tidybyte.core.data.prefs.AppSettings
import com.sakshammittal.tidybyte.core.data.scan.DefaultScanRepository
import com.sakshammittal.tidybyte.core.data.scan.SavedScanStore
import com.sakshammittal.tidybyte.core.designsystem.component.LibraryHeader
import com.sakshammittal.tidybyte.core.designsystem.theme.TidyTheme
import com.sakshammittal.tidybyte.core.designsystem.titleRes
import com.sakshammittal.tidybyte.core.media.api.CleanupTool
import com.sakshammittal.tidybyte.core.media.api.SwipeFilter
import com.sakshammittal.tidybyte.core.work.snapshot.LibraryStats
import com.sakshammittal.tidybyte.fakes.FakeAccessRepository
import com.sakshammittal.tidybyte.fakes.FakeMediaRepository
import com.sakshammittal.tidybyte.fakes.mediaItem
import com.sakshammittal.tidybyte.feature.cleanup.home.CleanupHomeScreen
import com.sakshammittal.tidybyte.feature.storage.DASHBOARD_LIST_TAG
import com.sakshammittal.tidybyte.feature.storage.LibraryFigures
import com.sakshammittal.tidybyte.feature.storage.StorageBucketer
import com.sakshammittal.tidybyte.feature.storage.StorageDashboardContent
import com.sakshammittal.tidybyte.feature.storage.StorageDashboardState
import com.sakshammittal.tidybyte.feature.storage.storageDevice
import com.sakshammittal.tidybyte.feature.storage.storageLibrary
import com.sakshammittal.tidybyte.feature.swipe.deck.DECK
import com.sakshammittal.tidybyte.feature.swipe.deck.DeckAction
import com.sakshammittal.tidybyte.feature.swipe.deck.DeckHarness
import com.sakshammittal.tidybyte.feature.swipe.deck.topCard
import com.sakshammittal.tidybyte.feature.swipe.home.SwipeHomeContent
import com.sakshammittal.tidybyte.feature.swipe.home.SwipeHomeCounts
import java.io.File
import kotlin.math.abs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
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
 * AND-47 (RTL pass): the swipe home, the swipe deck, the Cleanup home and the Storage dashboard in Arabic (`ar`) and
 * Hebrew (`iw`). Each test reads the layout direction that Compose gives the screen, and does not force one, so a
 * screen that ignores the locale fails. The assertions compare bounds, not pixels.
 */
@RunWith(AndroidJUnit4::class)
class RtlScreensTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val context = ApplicationProvider.getApplicationContext<Context>()

    /** Sets [content] and returns the layout direction that Compose gave it. */
    private fun setContentReadingDirection(content: @Composable () -> Unit): LayoutDirection {
        var direction = LayoutDirection.Ltr
        composeRule.setContent {
            direction = LocalLayoutDirection.current
            content()
        }
        composeRule.waitForIdle()
        return direction
    }

    /**
     * AND-14 (PRD §2.1): each filter card puts its icon first and its chevron last. In RTL the icon is on the right, so
     * the title sits nearer the right edge than the left edge. The icons have no labels, so the card edges stand for them.
     */
    private fun assertSwipeHomeInRtl() {
        val direction = setContentReadingDirection {
            TidyTheme {
                SwipeHomeContent(
                    counts = SwipeHomeCounts(total = 6, reviewed = 2, marked = emptyMap()),
                    default = SwipeFilter.NotSwipedYet,
                    onStart = {},
                    onPickDate = {},
                    onPickAlbum = {},
                )
            }
        }
        assertEquals(LayoutDirection.Rtl, direction)
        val title = context.getString(R.string.not_swiped_yet)
        val card = composeRule.onNode(hasText(title) and hasClickAction()).fetchSemanticsNode().boundsInRoot
        val text = composeRule.onNodeWithText(title, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val leftGap = text.left - card.left
        val rightGap = card.right - text.right
        assertTrue("title is not nearer the right edge", rightGap < leftGap)
        // The app bar title is the first item of the bar. The card is centred on the screen, so its centre is the midline.
        val bar = composeRule.onNodeWithText(context.getString(R.string.swipe)).fetchSemanticsNode().boundsInRoot
        assertTrue("app bar title is not on the right half", bar.center.x > (card.left + card.right) / 2)
    }

    @Test
    @Config(qualifiers = "ar-w412dp-h915dp")
    fun and14SwipeHomeLaysOutRightToLeftInArabic() = assertSwipeHomeInRtl()

    @Test
    @Config(qualifiers = "iw-w412dp-h915dp")
    fun and14SwipeHomeLaysOutRightToLeftInHebrew() = assertSwipeHomeInRtl()

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(qualifiers = "ar-w412dp-h915dp")
    fun arabicTabTitlesFitOnOneLineAtPhoneWidth() {
        val titles = listOf(R.string.swipe, R.string.cleanup, R.string.storage, R.string.settings)
        composeRule.setContent {
            TidyTheme {
                Column { titles.forEach { LibraryHeader(it) } }
            }
        }
        for (title in titles) {
            val label = context.getString(title)
            val node = composeRule.onNodeWithText(label).fetchSemanticsNode()
            assertEquals(label, 1, checkNotNull(layoutOf(node)).lineCount)
        }
    }

    private val harness = DeckHarness((1L..4L).map { mediaItem(it) })

    /** Sets the deck and returns the layout direction that Compose gave it. */
    private fun setDeck(): LayoutDirection = setContentReadingDirection { TidyTheme { harness.Deck() } }

    private fun drag(dxFraction: Float) {
        composeRule.topCard().performTouchInput {
            swipe(center, center + Offset(width * dxFraction, 0f), durationMillis = 1500)
        }
        composeRule.waitForIdle()
    }

    /** SAFE-01 (PRD §12): in Hebrew a drag toward the end edge (right) deletes, and a drag toward the start edge keeps. */
    @Test
    @Config(qualifiers = "iw-w412dp-h915dp")
    fun safe01HebrewDragRightDeletesAndDragLeftKeeps() {
        assertEquals(LayoutDirection.Rtl, setDeck())
        drag(0.45f)
        drag(-0.45f)
        assertEquals(listOf(1L to DeckAction.Delete, 2L to DeckAction.Keep), harness.decisions)
    }

    /** SAFE-01 (PRD §2.4): the arrow keys mirror in Hebrew. Right deletes and Left keeps. */
    @Test
    @Config(qualifiers = "iw-w412dp-h915dp")
    fun safe01HebrewArrowKeysMirror() {
        assertEquals(LayoutDirection.Rtl, setDeck())
        val deck = composeRule.onNodeWithTag(DECK)
        deck.performKeyInput { pressKey(Key.DirectionRight) }
        deck.performKeyInput { pressKey(Key.DirectionLeft) }
        composeRule.waitForIdle()
        assertEquals(listOf(1L to DeckAction.Delete, 2L to DeckAction.Keep), harness.decisions)
    }

    /** SAFE-01 (PRD §2.4): the button row mirrors in Hebrew, so Delete sits to the right of Keep. */
    @Test
    @Config(qualifiers = "iw-w412dp-h915dp")
    fun safe01HebrewButtonRowPutsDeleteOnTheRight() {
        assertEquals(LayoutDirection.Rtl, setDeck())
        val delete = composeRule.onNodeWithContentDescription(context.getString(R.string.delete_2)).fetchSemanticsNode().boundsInRoot
        val keep = composeRule.onNodeWithContentDescription(context.getString(R.string.keep_2)).fetchSemanticsNode().boundsInRoot
        assertTrue("delete ${delete.left} should be right of keep ${keep.left}", delete.left > keep.left)
    }

    @get:Rule
    val tmp = TemporaryFolder()

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val scans by lazy { DefaultScanRepository(appScope, SavedScanStore(File(tmp.root, "scans")), media, FakeAccessRepository()) }
    private val media = FakeMediaRepository()
    private val settings = MutableStateFlow(AppSettings())

    @After
    fun tearDown() = appScope.cancel()

    private fun card(tool: CleanupTool) =
        composeRule.onNode(hasText(context.getString(tool.titleRes)) and hasClickAction()).fetchSemanticsNode().boundsInRoot

    /**
     * AND-22 (PRD §3.1): in Arabic and Hebrew the Free Up Space tools fill a row from the right. Duplicates is the first
     * tool of the group, so its card sits on the right of Similar, and both share one top edge.
     */
    private fun assertCleanupHomeInRtl() {
        val direction = setContentReadingDirection {
            TidyTheme { CleanupHomeScreen(media, scans, settings, onOpen = {}) }
        }
        composeRule.waitUntil(5_000) {
            composeRule.onAllNodes(hasText(context.getString(R.string.not_scanned))).fetchSemanticsNodes().isNotEmpty()
        }
        assertEquals(LayoutDirection.Rtl, direction)
        val duplicates = card(CleanupTool.Duplicates)
        val similar = card(CleanupTool.Similar)
        assertTrue("cards are not in one row", abs(duplicates.top - similar.top) < 1f)
        assertTrue("Duplicates is not on the right of Similar", duplicates.left > similar.left)
    }

    @Test
    @Config(qualifiers = "ar-w412dp-h915dp")
    fun and22CleanupHomeLaysOutRightToLeftInArabic() = assertCleanupHomeInRtl()

    @Test
    @Config(qualifiers = "iw-w412dp-h915dp")
    fun and22CleanupHomeLaysOutRightToLeftInHebrew() = assertCleanupHomeInRtl()

    private val figures = LibraryFigures(
        stats = LibraryStats.build(storageLibrary, 10_000_000, storageDevice),
        byYear = StorageBucketer.byYear(storageLibrary),
        bySource = StorageBucketer.bySource(storageLibrary),
    )

    /**
     * AND-37 (PRD §4.1): each Library Breakdown legend row puts its label first and its size last. In RTL the label sits
     * on the right of its size. The row is clickable, so its texts are read from the unmerged tree.
     */
    private fun assertStorageInRtl() {
        val direction = setContentReadingDirection {
            TidyTheme {
                StorageDashboardContent(
                    state = StorageDashboardState(figures = figures, device = storageDevice),
                    onRefresh = {},
                    onSetMode = {},
                    onOpenTool = {},
                    onOpenActivity = {},
                    onOpenRecentlyDeleted = {},
                    onOpenSwipe = {},
                    onOpenStorageSettings = {},
                    onSelectMore = {},
                )
            }
        }
        assertEquals(LayoutDirection.Rtl, direction)
        composeRule.onNode(hasTestTag(DASHBOARD_LIST_TAG)).performScrollToIndex(1)
        val label = composeRule.onNodeWithText(context.getString(R.string.storage_legend_photos), useUnmergedTree = true)
            .fetchSemanticsNode().boundsInRoot
        val size = Formatter.formatShortFileSize(context, figures.stats.photoBytes)
        val value = composeRule.onNodeWithText(size, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        assertTrue("label is not on the right of its size", label.left > value.left)
    }

    @Test
    @Config(qualifiers = "ar-w412dp-h915dp")
    fun and37StorageLaysOutRightToLeftInArabic() = assertStorageInRtl()

    @Test
    @Config(qualifiers = "iw-w412dp-h915dp")
    fun and37StorageLaysOutRightToLeftInHebrew() = assertStorageInRtl()
}
