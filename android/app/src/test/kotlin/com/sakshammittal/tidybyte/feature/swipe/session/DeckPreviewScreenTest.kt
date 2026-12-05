package com.sakshammittal.tidybyte.feature.swipe.session

import android.graphics.Bitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sakshammittal.tidybyte.core.data.db.SwipeRecord
import com.sakshammittal.tidybyte.core.data.db.TidyDatabase
import com.sakshammittal.tidybyte.core.data.prefs.AppSettings
import com.sakshammittal.tidybyte.core.designsystem.theme.TidyTheme
import com.sakshammittal.tidybyte.core.media.api.SwipeDecision
import com.sakshammittal.tidybyte.core.media.api.SwipeFilter
import com.sakshammittal.tidybyte.core.media.api.deckKey
import com.sakshammittal.tidybyte.fakes.FakeMediaRepository
import com.sakshammittal.tidybyte.fakes.FakeThumbnailLoader
import com.sakshammittal.tidybyte.fakes.mediaItem
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w412dp-h915dp-xhdpi")
class DeckPreviewScreenTest {
    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var db: TidyDatabase
    private val library = listOf(
        mediaItem(1, sizeBytes = 300), mediaItem(2, sizeBytes = 900), mediaItem(3, sizeBytes = 100), mediaItem(4, sizeBytes = 500),
    )
    private val media = FakeMediaRepository(library)
    private val loader = FakeThumbnailLoader(thumbnail = { Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888).asImageBitmap() })
    private var exits = 0

    @Before
    fun setUp() = runBlocking {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), TidyDatabase::class.java).build()
        db.deck().upsertRecord(SwipeRecord(library[0].key, SwipeDecision.Kept, null, 1))
    }

    @After
    fun tearDown() = db.close()

    private fun show(filter: SwipeFilter) {
        composeRule.setContent {
            TidyTheme { DeckPreviewScreen(filter, media, db.deck(), flowOf(AppSettings(hasSeenZoomHint = true)), loader, onExit = { exits++ }) }
        }
        composeRule.waitUntil(5_000) { composeRule.onAllNodes(hasText(" of ", substring = true)).fetchSemanticsNodes().isNotEmpty() }
    }

    @Test
    fun notSwipedYetAndLargestFirstLeaveOutSwipedKeys() = runBlocking {
        assertEquals(listOf(2L, 3L, 4L), previewItems(SwipeFilter.NotSwipedYet, media, db.deck()).map { it.id }.sorted())
        assertEquals(listOf(2L, 4L, 3L), previewItems(SwipeFilter.LargestFirst, media, db.deck()).map { it.id })
        assertEquals(4, previewItems(SwipeFilter.AllMedia, media, db.deck()).size)
        assertEquals(0, previewItems(SwipeFilter.Custom("handoff"), media, db.deck()).size)
    }

    @Test
    fun countsDecisionsInMemoryAndWritesNothing() {
        show(SwipeFilter.AllMedia)
        composeRule.onNodeWithText("1 of 4").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Keep").performClick()
        composeRule.onNodeWithContentDescription("Delete").performClick()
        composeRule.onNodeWithContentDescription("Add to Album").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("4 of 4").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Skip").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText("All Caught Up!").assertIsDisplayed()
        composeRule.onNodeWithText("Undo").performClick()
        composeRule.onNodeWithText("4 of 4").assertIsDisplayed()

        runBlocking {
            assertEquals(listOf(library[0].key), db.deck().swipedKeys())
            assertEquals(emptyList<Any>(), db.deck().decisions(SwipeFilter.AllMedia.deckKey!!))
            assertEquals(emptyList<Any>(), db.deck().allMarked().first())
        }
        assertEquals(library, media.library)
    }

    @Test
    fun worstShotsSaysItWaitsForTheQualityScan() {
        composeRule.setContent {
            TidyTheme { DeckPreviewScreen(SwipeFilter.WorstShots, media, db.deck(), flowOf(AppSettings()), loader, onExit = { exits++ }) }
        }
        composeRule.onNodeWithText("Available after the quality scan ships").assertIsDisplayed()
        // The only control is Exit.
        assertEquals(1, composeRule.onAllNodes(hasClickAction()).fetchSemanticsNodes().size)
        composeRule.onNodeWithText("Exit").performClick()
        assertEquals(1, exits)
    }

    @Test
    fun anEmptyFilterSaysSo() {
        media.library = emptyList()
        composeRule.setContent {
            TidyTheme { DeckPreviewScreen(SwipeFilter.Screenshots, media, db.deck(), flowOf(AppSettings()), loader, onExit = {}) }
        }
        composeRule.waitUntil(5_000) { composeRule.onAllNodes(hasText("All Caught Up!")).fetchSemanticsNodes().isNotEmpty() }
        composeRule.onNodeWithText("No more photos to review with this filter.").assertIsDisplayed()
    }
}
