package com.sakshammittal.tidybyte.feature.swipe.deck

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sakshammittal.tidybyte.core.designsystem.theme.TidyTheme
import com.sakshammittal.tidybyte.core.media.api.MediaItem
import com.sakshammittal.tidybyte.fakes.mediaItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w412dp-h915dp-xhdpi")
class DeckAccessibilityTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun photoCardHasTheDecisionAndZoomActions() {
        val harness = DeckHarness((1L..3L).map { mediaItem(it) })
        composeRule.setContent { TidyTheme { harness.Deck() } }
        composeRule.waitForIdle()
        assertEquals(listOf("Keep", "Delete", "Skip", "Add to Album", "Zoom In"), composeRule.actionLabels())

        composeRule.runAction("Zoom In")
        assertTrue("Zoom Out" in composeRule.actionLabels())
        composeRule.runAction("Keep")
        composeRule.runAction("Skip")
        assertTrue("Undo" in composeRule.actionLabels())
        composeRule.runAction("Undo")
        assertEquals(listOf(1L to DeckAction.Keep, 2L to DeckAction.Skip), harness.decisions)
        assertEquals(2L, harness.queue.first().id)
    }

    @Test
    @Config(qualifiers = "w915dp-h412dp-land-xhdpi")
    fun landscapeKeepsFiveActionsAndGivesMostOfTheHeightToThePhoto() {
        val harness = DeckHarness(listOf(mediaItem(1)))
        composeRule.setContent { TidyTheme { harness.Deck() } }
        val deck = composeRule.onNodeWithTag(DECK).fetchSemanticsNode().boundsInRoot
        val card = composeRule.topCard().fetchSemanticsNode().boundsInRoot
        assertTrue("the photo should use at least three quarters of the deck", card.height >= deck.height * 0.75f)
        listOf("Delete", "Skip", "Undo", "Add to Album", "Keep").forEach {
            composeRule.onNodeWithContentDescription(it).assertIsDisplayed()
        }
    }

    @Test
    fun videoAndMotionCardsCanPlay() {
        val video = mediaItem(1, mimeType = "video/mp4")
        val motion = mediaItem(2)
        val played = mutableListOf<MediaItem>()
        val harness = DeckHarness(listOf(video, motion))
        composeRule.setContent {
            TidyTheme {
                harness.Deck(
                    onPlayMotion = { played += it },
                    playerFactory = { CountingPlayer() },
                    cardFor = { DeckCard(it, isMotionPhoto = it.id == 2L) },
                )
            }
        }
        composeRule.waitForIdle()
        val videoActions = composeRule.actionLabels()
        assertTrue("Play Video" in videoActions)
        assertFalse("Zoom In" in videoActions)

        composeRule.runAction("Keep")
        assertTrue("Play Motion" in composeRule.actionLabels())
        composeRule.runAction("Play Motion")
        assertEquals(listOf(motion), played)
    }

    @Test
    fun theLabelSaysDeleteIsOffUntilThePhotoShows() {
        val harness = DeckHarness(listOf(mediaItem(1)))
        harness.hanging += mediaItem(1).key
        composeRule.setContent { TidyTheme { harness.Deck() } }
        composeRule.waitForIdle()
        val label = composeRule.topCard().fetchSemanticsNode().config[SemanticsProperties.ContentDescription].single()
        assertTrue(label, label.endsWith("Not loaded yet. Delete is off until it shows."))
    }

    @Test
    fun buttonClickLabelsDoNotRepeatDoubleTap() {
        val harness = DeckHarness(listOf(mediaItem(1)))
        composeRule.setContent { TidyTheme { harness.Deck() } }
        composeRule.waitForIdle()
        val buttons = composeRule.onAllNodes(hasClickAction()).fetchSemanticsNodes()
        val names = buttons.mapNotNull { it.config.getOrNull(SemanticsProperties.ContentDescription)?.firstOrNull() }
        assertEquals(listOf("Delete", "Skip", "Undo", "Add to Album", "Keep"), names)
        for (node in buttons) {
            val label = node.config[SemanticsActions.OnClick].label
            assertTrue("missing click label", !label.isNullOrBlank())
            assertFalse(label!!, label.startsWith("Double-tap", ignoreCase = true))
        }
        composeRule.onNodeWithContentDescription("Skip").performClick()
    }
}
