package com.sakshammittal.tidybyte.feature.swipe.motion

import android.content.Context
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import com.sakshammittal.tidybyte.core.designsystem.component.LocalMediaChangesEnabled
import com.sakshammittal.tidybyte.core.designsystem.motion.SwipeMotion
import com.sakshammittal.tidybyte.core.designsystem.theme.LocalTidyColors
import com.sakshammittal.tidybyte.core.designsystem.theme.TidyColors
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sakshammittal.tidybyte.R
import com.sakshammittal.tidybyte.core.designsystem.theme.Appearance
import com.sakshammittal.tidybyte.core.designsystem.theme.Spacing
import com.sakshammittal.tidybyte.core.designsystem.theme.TidyTheme
import com.sakshammittal.tidybyte.core.media.api.MediaItem
import com.sakshammittal.tidybyte.fakes.FakeThumbnailLoader
import com.sakshammittal.tidybyte.fakes.mediaItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The Motion Photo review on screen (AND-34 part 2): the deck, the Convert gate (SAFE-02), the buttons and the end grid,
 * in light, dark, Arabic and 200 % font. Each button calls its callback. No screenshot.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [30], qualifiers = "w412dp-h915dp-xhdpi")
class MotionReviewRenderTest {
    @get:Rule
    val composeRule: ComposeContentTestRule = createComposeRule()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val library: List<MediaItem> = (1L..3L).map { mediaItem(it, "PXL_$it.MP.jpg", sizeBytes = 6_000_000) }
    private val keys = library.map { it.key }
    private val items = library.associateBy { it.key }
    private val thumbnails = FakeThumbnailLoader()

    /** The deck at its first photo. */
    private val fresh = MotionReviewDeck(ids = keys)

    /** The deck after three decisions: the grid lists the marked photos. */
    private val finished = MotionReviewDeck.of(keys, mapOf(keys[0] to true, keys[1] to false, keys[2] to true))
        .copy(index = 3, undoFloor = 3)

    /** Records the callbacks. [decideAccepts] is what [onDecide] answers. */
    private class Calls {
        val decided = mutableListOf<Boolean>()
        val toggled = mutableListOf<String>()
        var convertNow = 0
        var startOver = 0
        var opened = 0
        var decideAccepts = true
    }

    private fun content(
        appearance: Appearance,
        deck: MotionReviewDeck,
        review: Boolean,
        shown: Set<String>,
        reviewKeys: List<String>,
        calls: Calls,
        items: Map<String, MediaItem> = this.items,
        canChangeMedia: Boolean = true,
        onShown: (String, Boolean) -> Unit = { _, _ -> },
    ) {
        composeRule.setContent {
            CompositionLocalProvider(LocalMediaChangesEnabled provides canChangeMedia) {
                TidyTheme(appearance) {
                    MotionReviewContent(
                        deck = deck,
                        review = review,
                        reviewKeys = reviewKeys,
                        items = items,
                        shown = shown,
                        deleteOriginals = true,
                        thumbnails = thumbnails,
                        reduceMotion = true,
                        snackbar = SnackbarHostState(),
                        onExit = {},
                        onDecide = { convert -> calls.decided += convert; calls.decideAccepts },
                        onUndo = {},
                        onShown = onShown,
                        onOpenReview = { calls.opened++ },
                        onResume = {},
                        onToggle = { calls.toggled += it },
                        onDeleteOriginals = {},
                        onConvertNow = { calls.convertNow++ },
                        onDiscard = {},
                        onStartOver = { calls.startOver++ },
                    )
                }
            }
        }
    }

    /**
     * The button of [label]. Its semantics merge, so the label is its text, or its icon's description when the label is
     * hidden at 200 % font. Stamps carry the same text but no button role.
     */
    private fun button(label: String) = composeRule.onNode(
        SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button) and (hasText(label) or hasContentDescription(label)),
    )

    /** Every element of the screen fits the window: no text is clipped at the edge (200 % font included). */
    private fun assertInside(vararg labels: String) {
        val root = composeRule.onRoot().fetchSemanticsNode().boundsInRoot
        labels.forEach { label ->
            composeRule.onAllNodesWithText(label).fetchSemanticsNodes().forEach {
                assertTrue("'$label' ${it.boundsInRoot} inside $root", it.boundsInRoot.left >= 0f && it.boundsInRoot.right <= root.right)
            }
        }
    }

    private fun string(id: Int) = context.getString(id)

    private fun renderDeck(name: String, appearance: Appearance) {
        content(appearance, fresh, review = false, shown = setOf(keys[0]), reviewKeys = emptyList(), calls = Calls())
        composeRule.waitForIdle()
        button(string(R.string.convert)).assertIsDisplayed()
        button(string(R.string.keep_2)).assertIsDisplayed()
        composeRule.onAllNodesWithText(string(R.string.platform_live_photo)).onFirst().assertIsDisplayed()
        assertInside(string(R.string.convert), string(R.string.keep_2), string(R.string.undo))
    }

    private fun renderGrid(name: String, appearance: Appearance) {
        content(appearance, finished, review = true, shown = emptySet(), reviewKeys = listOf(keys[0], keys[2]), calls = Calls())
        composeRule.waitForIdle()
        button(string(R.string.convert_now)).assertIsDisplayed()
        button(string(R.string.keep_for_later)).assertIsDisplayed()
        button(string(R.string.start_over)).assertIsDisplayed()
        assertInside(string(R.string.convert_now), string(R.string.keep_for_later), string(R.string.discard), string(R.string.start_over))
        assertTrue("$name: two rows", composeRule.onAllNodesWithText(string(R.string.convert)).fetchSemanticsNodes().size >= 2)
    }

    @Test fun aFailedThumbnailCanBeRetriedWithoutDecidingTheCard() {
        var shownTop = false
        val calls = Calls()
        content(Appearance.Light, fresh, false, emptySet(), emptyList(), calls) { id, shown ->
            if (id == keys[0]) shownTop = shown
        }
        val retry = button(string(R.string.try_loading_again))
        retry.assertIsDisplayed()
        composeRule.runOnIdle { thumbnails.thumbnail = { ImageBitmap(8, 8) } }
        retry.performClick()
        composeRule.waitForIdle()
        assertTrue(shownTop)
        assertEquals(emptyList<Boolean>(), calls.decided)
    }

    @Test fun deckLight() = renderDeck("light", Appearance.Light)
    @Test fun deckDark() = renderDeck("dark", Appearance.Dark)
    @Test @Config(qualifiers = "+ar") fun deckArabic() = renderDeck("ar", Appearance.System)
    @Test @Config(fontScale = 2f) fun deckLargeFont() = renderDeck("font200", Appearance.Light)

    @Test fun gridAnnouncesCheckedStateOfTheOriginalsSwitchAndReviewRows() {
        content(Appearance.Light, finished, review = true, shown = emptySet(), reviewKeys = listOf(keys[0]), calls = Calls())
        composeRule.onNode(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch)).assertIsOn()
        composeRule.onNode(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Checkbox)).assertIsOn()
    }

    @Test fun gridLight() = renderGrid("light", Appearance.Light)
    @Test fun gridDark() = renderGrid("dark", Appearance.Dark)
    @Test @Config(qualifiers = "+ar") fun gridArabic() = renderGrid("ar", Appearance.System)
    @Test @Config(fontScale = 2f) fun gridLargeFont() = renderGrid("font200", Appearance.Light)

    /**
     * The end grid keeps the list gutter (`Spacing.lg`) on both sides, whatever the direction. The delete-originals label
     * and its switch, and Convert Now, must each sit between the two gutters.
     */
    private fun assertGrid(name: String, appearance: Appearance) {
        content(appearance, finished, review = true, shown = emptySet(), reviewKeys = listOf(keys[0], keys[2]), calls = Calls())
        composeRule.waitForIdle()
        val screen = composeRule.onRoot().fetchSemanticsNode().boundsInRoot
        val gutter = Spacing.lg.value * context.resources.displayMetrics.density
        val label = composeRule.onNodeWithText(string(R.string.delete_originals), useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val switch = composeRule.onNodeWithTag(DELETE_ORIGINALS_SWITCH_TAG, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val convertNow = button(string(R.string.convert_now)).fetchSemanticsNode().boundsInRoot
        val inside = { r: Rect -> r.left >= gutter && r.right <= screen.right - gutter }
        assertTrue("$name: label $label is outside the gutters", inside(label))
        assertTrue("$name: switch $switch is outside the gutters", inside(switch))
        assertTrue("$name: Convert Now $convertNow is outside the gutters", inside(convertNow))
    }

    @Test fun gridGutterLight() = assertGrid("light", Appearance.Light)
    @Test @Config(qualifiers = "+ar") fun gridGutterArabic() = assertGrid("ar", Appearance.System)
    @Test @Config(fontScale = 2f) fun gridGutterLargeFont() = assertGrid("font200", Appearance.Light)

    // Buttons (SAFE-02 on screen)

    @Test fun convertIsOffUntilTheImageShows() {
        val calls = Calls()
        content(Appearance.Light, fresh, review = false, shown = emptySet(), reviewKeys = emptyList(), calls = calls)
        composeRule.waitForIdle()
        // The control is disabled. A click on it must not reach the callback.
        button(string(R.string.convert)).assertIsNotEnabled().performClick()
        assertTrue(calls.decided.isEmpty())
    }

    @Test fun convertAndKeepCallTheirDecisionOnceTheImageShows() {
        val calls = Calls()
        content(Appearance.Light, fresh, review = false, shown = setOf(keys[0]), reviewKeys = emptyList(), calls = calls)
        composeRule.waitForIdle()
        button(string(R.string.convert)).assertIsEnabled().performClick()
        button(string(R.string.keep_2)).assertIsEnabled().performClick()
        assertEquals(listOf(true, false), calls.decided)
    }

    @Test fun readOnlyModeAllowsKeepWithoutConversion() {
        val calls = Calls()
        content(
            Appearance.Light, fresh, review = false, shown = setOf(keys[0]), reviewKeys = emptyList(),
            calls = calls, canChangeMedia = false,
        )
        button(string(R.string.convert)).assertIsNotEnabled()
        val actions = composeRule.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.CustomActions))
            .fetchSemanticsNode().config[SemanticsActions.CustomActions]
        assertTrue(actions.none { it.label == string(R.string.convert) })
        button(string(R.string.keep_2)).assertIsEnabled().performClick()
        assertEquals(listOf(false), calls.decided)
    }

    @Test fun readOnlyModeBlocksPreviouslyMarkedConversions() {
        val calls = Calls()
        content(
            Appearance.Light, finished, review = true, shown = emptySet(), reviewKeys = listOf(keys[0], keys[2]),
            calls = calls, canChangeMedia = false,
        )
        button(string(R.string.convert_now)).assertIsNotEnabled()
        assertEquals(0, calls.convertNow)
    }

    @Test fun aRefusedConvertIsReportedBack() {
        val calls = Calls().apply { decideAccepts = false }
        content(Appearance.Light, fresh, review = false, shown = setOf(keys[0]), reviewKeys = emptyList(), calls = calls)
        composeRule.waitForIdle()
        button(string(R.string.convert)).performClick()
        assertEquals(listOf(true), calls.decided)
    }

    @Test fun doneOpensTheGrid() {
        val calls = Calls()
        content(Appearance.Light, fresh, review = false, shown = emptySet(), reviewKeys = emptyList(), calls = calls)
        composeRule.waitForIdle()
        button(string(R.string.done)).performClick()
        assertEquals(1, calls.opened)
    }

    @Test fun convertNowIsOffWithNothingMarked() {
        val calls = Calls()
        val none = MotionReviewDeck.of(keys, mapOf(keys[0] to false, keys[1] to false, keys[2] to false)).copy(index = 3, undoFloor = 3)
        content(Appearance.Light, none, review = true, shown = emptySet(), reviewKeys = keys, calls = calls)
        composeRule.waitForIdle()
        button(string(R.string.convert_now)).assertIsNotEnabled().performClick()
        assertEquals(0, calls.convertNow)
    }

    @Test fun convertNowRunsWithMarks() {
        val calls = Calls()
        content(Appearance.Light, finished, review = true, shown = emptySet(), reviewKeys = listOf(keys[0], keys[2]), calls = calls)
        composeRule.waitForIdle()
        button(string(R.string.convert_now)).assertIsEnabled().performClick()
        assertEquals(1, calls.convertNow)
    }

    @Test fun aRowTogglesItsPhoto() {
        val calls = Calls()
        content(Appearance.Light, finished, review = true, shown = emptySet(), reviewKeys = listOf(keys[0], keys[2]), calls = calls)
        composeRule.waitForIdle()
        composeRule.onAllNodes(
            SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Checkbox) and hasText(string(R.string.convert), substring = true),
        ).onFirst().performClick()
        assertEquals(listOf(keys[0]), calls.toggled)
    }

    @Test fun startOverRunsItsCallback() {
        val calls = Calls()
        content(Appearance.Light, finished, review = true, shown = emptySet(), reviewKeys = listOf(keys[0], keys[2]), calls = calls)
        composeRule.waitForIdle()
        button(string(R.string.start_over)).performClick()
        assertEquals(1, calls.startOver)
    }

    // The top bar while Convert Now checks the marks

    @Test fun undoIsHiddenWhileConvertNowStarts() {
        // Finished in this visit, so the top bar offers Undo.
        val undoable = finished.copy(undoFloor = 0)
        var starting by mutableStateOf(false)
        composeRule.setContent {
            TidyTheme(Appearance.Light) {
                MotionReviewContent(
                    deck = undoable, review = true, reviewKeys = listOf(keys[0], keys[2]), items = items, shown = emptySet(),
                    deleteOriginals = false, thumbnails = thumbnails, reduceMotion = true, snackbar = SnackbarHostState(),
                    onExit = {}, onDecide = { true }, onUndo = {}, onShown = { _, _ -> }, onOpenReview = {}, onResume = {},
                    onToggle = {}, onDeleteOriginals = {}, onConvertNow = {}, onDiscard = {}, onStartOver = {},
                    startingConversion = starting,
                )
            }
        }
        button(string(R.string.undo)).assertIsDisplayed()
        composeRule.runOnIdle { starting = true }
        button(string(R.string.undo)).assertDoesNotExist()
    }

    // Unknown sizes (SAFE-19)

    @Test fun anUnknownSizeReadsSizeUnknown() {
        val unknown = items + (keys[0] to library[0].copy(sizeBytes = 0))
        content(Appearance.Light, finished, review = true, shown = emptySet(), reviewKeys = listOf(keys[0]), calls = Calls(), items = unknown)
        composeRule.onNodeWithText(string(R.string.size_unknown)).assertIsDisplayed()
        composeRule.onNodeWithText("0 B").assertDoesNotExist()
    }

    @Test fun theTopCardLabelReadsSizeUnknown() {
        val unknown = items + (keys[0] to library[0].copy(sizeBytes = 0))
        content(Appearance.Light, fresh, review = false, shown = emptySet(), reviewKeys = emptyList(), calls = Calls(), items = unknown)
        val label = composeRule.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.CustomActions))
            .fetchSemanticsNode().config[SemanticsProperties.ContentDescription].single()
        assertTrue(label, label.endsWith(string(R.string.size_unknown)))
    }

    // Colors: Convert is the green forward action, Keep the neutral one (iOS LivePhotoSwipeReview)

    @Test fun convertIsGreenAndKeepIsNeutral() {
        lateinit var colors: TidyColors
        composeRule.setContent {
            TidyTheme(Appearance.Light) {
                colors = LocalTidyColors.current
                MotionReviewContent(
                    deck = fresh, review = false, reviewKeys = emptyList(), items = items, shown = setOf(keys[0]),
                    deleteOriginals = false, thumbnails = thumbnails, reduceMotion = true, snackbar = SnackbarHostState(),
                    onExit = {}, onDecide = { true }, onUndo = {}, onShown = { _, _ -> }, onOpenReview = {}, onResume = {},
                    onToggle = {}, onDeleteOriginals = {}, onConvertNow = {}, onDiscard = {}, onStartOver = {},
                )
            }
        }
        composeRule.waitForIdle()
        assertEquals(colors.keepFill, circleFill(string(R.string.convert)))
        assertEquals(colors.neutralFill, circleFill(string(R.string.keep_2)))
    }

    /** The fill of the circle of the button [label]: a pixel between the circle's edge and its icon. */
    private fun circleFill(label: String): Color {
        val node = button(label)
        val image = node.captureToImage().toPixelMap()
        val circle = 60.dp.value * context.resources.displayMetrics.density
        return image[image.width / 2, (circle * 0.12f).toInt()]
    }

    // One keyed card loop

    @Test fun theNextCardComesUpWithoutLoadingAgain() {
        thumbnails.thumbnail = { ImageBitmap(8, 8) }
        val events = mutableListOf<Pair<String, Boolean>>()
        var deck by mutableStateOf(fresh)
        composeRule.setContent {
            TidyTheme(Appearance.Light) {
                MotionReviewContent(
                    deck = deck, review = false, reviewKeys = emptyList(), items = items, shown = setOf(keys[0], keys[1]),
                    deleteOriginals = false, thumbnails = thumbnails, reduceMotion = false, snackbar = SnackbarHostState(),
                    onExit = {}, onDecide = { convert -> deck = deck.decide(convert); true }, onUndo = {},
                    onShown = { key, on -> events += key to on }, onOpenReview = {}, onResume = {},
                    onToggle = {}, onDeleteOriginals = {}, onConvertNow = {}, onDiscard = {}, onStartOver = {},
                )
            }
        }
        composeRule.waitForIdle()
        assertTrue(events.toString(), keys[1] to true in events)
        val loads = thumbnails.loaded.count { it == keys[1] }
        events.clear()
        button(string(R.string.keep_2)).performClick()
        composeRule.waitForIdle()
        // The second photo was already on screen under the first: it stays shown and is not loaded again.
        assertTrue(events.toString(), keys[1] to false !in events)
        assertEquals(loads, thumbnails.loaded.count { it == keys[1] })
    }

    // Reduce Swipe Motion (PRD §2.3)

    private fun dragTopCard(reduceMotion: Boolean): Pair<Rect, Rect> {
        // A loaded photo: a failed one puts its retry button where the drag starts.
        thumbnails.thumbnail = { ImageBitmap(8, 8) }
        composeRule.setContent {
            TidyTheme(Appearance.Light) {
                MotionReviewContent(
                    deck = fresh, review = false, reviewKeys = emptyList(), items = items, shown = setOf(keys[0]),
                    deleteOriginals = false, thumbnails = thumbnails, reduceMotion = reduceMotion, snackbar = SnackbarHostState(),
                    onExit = {}, onDecide = { true }, onUndo = {}, onShown = { _, _ -> }, onOpenReview = {}, onResume = {},
                    onToggle = {}, onDeleteOriginals = {}, onConvertNow = {}, onDiscard = {}, onStartOver = {},
                )
            }
        }
        composeRule.waitForIdle()
        val card = composeRule.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.CustomActions))
        val before = card.fetchSemanticsNode().boundsInRoot
        card.performTouchInput {
            down(center)
            moveBy(Offset(40f, 0f))
            moveBy(Offset(40f, 0f))
            moveBy(Offset(40f, 0f))
        }
        composeRule.waitForIdle()
        return before to card.fetchSemanticsNode().boundsInRoot
    }

    @Test fun reduceMotionDrawsAQuarterOfTheDragWithNoTilt() {
        val (before, during) = dragTopCard(reduceMotion = true)
        val moved = during.left - before.left
        // 120 px of drag past the touch slop draws as about 30 px, and the card does not turn.
        assertTrue("moved $moved", moved > 0f && moved <= 120f * SwipeMotion.REDUCED_TRAVEL + 1f)
        assertEquals(before.height, during.height, 1f)
    }

    @Test fun fullMotionFollowsTheDragAndTilts() {
        val (before, during) = dragTopCard(reduceMotion = false)
        // The right edge leaves the window, so compare the left edges; a turned card's bounds grow taller.
        assertTrue("moved ${during.left - before.left}", during.left - before.left > 120f * SwipeMotion.REDUCED_TRAVEL + 1f)
        assertTrue("tilted ${during.height} vs ${before.height}", during.height > before.height + 1f)
    }
}
