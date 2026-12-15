package com.sakshammittal.tidybyte.feature.swipe.home

import androidx.compose.material3.Text
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sakshammittal.tidybyte.core.data.db.AssetFingerprint
import com.sakshammittal.tidybyte.core.data.db.SwipeRecord
import com.sakshammittal.tidybyte.core.data.db.TidyDatabase
import com.sakshammittal.tidybyte.core.data.prefs.AppSettings
import com.sakshammittal.tidybyte.core.designsystem.theme.TidyTheme
import com.sakshammittal.tidybyte.core.media.api.DeckDecision
import com.sakshammittal.tidybyte.core.media.api.MediaRepository
import com.sakshammittal.tidybyte.core.media.api.SwipeDecision
import com.sakshammittal.tidybyte.core.media.api.SwipeFilter
import com.sakshammittal.tidybyte.core.media.api.deckKey
import com.sakshammittal.tidybyte.core.media.api.toQuery
import com.sakshammittal.tidybyte.fakes.FakeMediaRepository
import com.sakshammittal.tidybyte.fakes.FakeThumbnailLoader
import com.sakshammittal.tidybyte.fakes.mediaItem
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.flow.MutableStateFlow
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
class SwipeHomeTest {
    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var db: TidyDatabase
    private val library = (1L..4L).map { mediaItem(it) } + (5L..6L).map { mediaItem(it, relativePath = "Pictures/Trips/") }
    private val media = FakeMediaRepository(library)
    private val settings = MutableStateFlow(AppSettings())
    private val started = mutableListOf<SwipeFilter>()
    private val today = LocalDate.of(2026, 6, 15)

    @Before
    fun setUp() = runBlocking {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), TidyDatabase::class.java).build()
        val deck = db.deck()
        listOf(1L, 2L).forEach { deck.upsertRecord(SwipeRecord(library[it.toInt() - 1].key, SwipeDecision.Kept, null, 1)) }
        suspend fun mark(deckKey: String, key: String) =
            deck.record(deckKey, AssetFingerprint(key, 1, null, "x.jpg", "image/jpeg"), DeckDecision.Marked, null, "DCIM/Camera/", "s1", 1)
        mark("allMedia", library[2].key)
        mark("allMedia", "external_primary:999") // left the library: not counted
        mark("allMediaBefore.2025-01-01", library[3].key)
        mark("album.Pictures/Trips/", library[4].key)
    }

    @After
    fun tearDown() = db.close()

    private fun show(banners: Boolean = false) {
        composeRule.setContent {
            TidyTheme {
                SwipeHomeScreen(
                    media, db.deck(), settings, FakeThumbnailLoader(), onStart = { started += it },
                    banners = { if (banners) Text("BANNER") }, today = { today },
                )
            }
        }
        composeRule.waitUntil(5_000) { composeRule.onAllNodes(hasText("2 of 6 reviewed")).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun top(text: String) = composeRule.onNodeWithText(text).fetchSemanticsNode().positionInRoot.y

    @Test
    fun guideIsAvailableBeforeTheFirstReviewAndProgressUpdates() {
        val counts = mutableStateOf<SwipeHomeCounts?>(null)
        var opened = 0
        composeRule.setContent {
            TidyTheme {
                SwipeHomeContent(
                    counts.value, SwipeFilter.NotSwipedYet, onStart = { started += it },
                    onPickDate = {}, onPickAlbum = {}, onOpenGuide = { opened++ },
                )
            }
        }
        composeRule.onNodeWithText("0 of 0 reviewed").assertDoesNotExist()
        composeRule.onNodeWithContentDescription("Swipe Guide").assertIsDisplayed().performClick()
        assertEquals(1, opened)
        assertEquals(emptyList<SwipeFilter>(), started)
        composeRule.runOnIdle { counts.value = SwipeHomeCounts(6, 0, emptyMap()) }
        composeRule.onNodeWithText("0 of 6 reviewed").assertIsDisplayed()
        composeRule.runOnIdle { counts.value = SwipeHomeCounts(6, 6, emptyMap()) }
        composeRule.onNodeWithText("6 of 6 reviewed").assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "w320dp-h640dp-xhdpi", fontScale = 2f)
    fun largePrintKeepsTheMainActionAndLastFilterReachable() {
        show()
        composeRule.onNodeWithText("Start with Not Swiped Yet").performScrollTo().assertIsDisplayed().performClick()
        assertEquals(listOf<SwipeFilter>(SwipeFilter.NotSwipedYet), started)
        composeRule.onNodeWithText("Specific Album").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun sectionsAndCardsAreInIosOrder() {
        show(banners = true)
        val order = listOf(
            "BANNER", "Swipe to Organize", "Not Swiped Yet", "Worst Shots", "Largest First", "All Media",
            "Photos Before a Date", "Not in Any Album", "Specific Album",
        ).map(::top)
        assertEquals(order.sorted(), order)
        composeRule.onAllNodesWithText("Scans library").fetchSemanticsNodes().let { assertEquals(2, it.size) }
    }

    @Test
    fun countsComeFromTheLibraryAndTheMarks() {
        show()
        composeRule.onNodeWithText("2 of 6 reviewed").assertIsDisplayed()
        composeRule.onNodeWithText("6").assertExists()
        // allMedia, the date prefix and the album prefix each hold one live mark.
        assertEquals(3, composeRule.onAllNodesWithText("1 item marked for deletion").fetchSemanticsNodes().size)

        runBlocking { media.emitChange(removedKeys = setOf(library[2].key)) }
        composeRule.waitUntil(5_000) { composeRule.onAllNodes(hasText("2 of 5 reviewed")).fetchSemanticsNodes().isNotEmpty() }
        assertEquals(2, composeRule.onAllNodesWithText("1 item marked for deletion").fetchSemanticsNodes().size)
    }

    @Test
    fun everyCardStartsItsFilter() {
        show()
        listOf("Start with Not Swiped Yet", "Not Swiped Yet", "Worst Shots", "Largest First", "All Media", "Not in Any Album").forEach {
            composeRule.onNodeWithText(it).performScrollTo().performClick()
        }
        assertEquals(
            listOf(SwipeFilter.NotSwipedYet, SwipeFilter.NotSwipedYet, SwipeFilter.WorstShots, SwipeFilter.LargestFirst, SwipeFilter.AllMedia, SwipeFilter.NotInAnyAlbum),
            started,
        )
        assertEquals(listOf("notSwipedYet", "notSwipedYet", "worstShots", "largestFirst", "allMedia", "notInAnyAlbum"), started.map { it.deckKey })
    }

    @Test
    fun theDefaultFilterComesFromSettings() {
        settings.value = AppSettings(defaultSwipeFilter = SwipeFilter.AllMedia)
        show()
        composeRule.onNodeWithText("Start with All Media").performClick()
        assertEquals(listOf<SwipeFilter>(SwipeFilter.AllMedia), started)
        // The hero button names the default, so no card repeats it.
        composeRule.onNodeWithText("Default").assertDoesNotExist()
    }

    @Test
    fun dateSheetDefaultsToOneYearAgoAndRunsToTheEndOfTheDay() {
        show()
        composeRule.onNodeWithText("Photos Before a Date").performScrollTo().performClick()
        composeRule.onNodeWithText("Start").performClick()
        composeRule.waitForIdle()
        val filter = started.single() as SwipeFilter.AllMediaBefore
        assertEquals(LocalDate.of(2025, 6, 15), LocalDate.ofEpochDay(filter.epochDay))
        assertEquals("allMediaBefore.2025-06-15", filter.deckKey)
        val zone = ZoneId.of("Asia/Kolkata")
        val endOfDay = LocalDate.of(2025, 6, 16).atStartOfDay(zone).toInstant().toEpochMilli() - 1
        assertEquals(endOfDay, filter.toQuery(zone)!!.takenAtOrBeforeMs)
    }

    @Test
    fun datePresetsMoveTheCutoff() {
        show()
        composeRule.onNodeWithText("Photos Before a Date").performScrollTo().performClick()
        composeRule.onNodeWithText("6 Months").performClick()
        composeRule.onNodeWithText("Start").performClick()
        composeRule.onNodeWithText("Photos Before a Date").performScrollTo().performClick()
        composeRule.onNodeWithText("3 Years").performClick()
        composeRule.onNodeWithText("Start").performClick()
        composeRule.waitForIdle()
        assertEquals(
            listOf(LocalDate.of(2025, 12, 15), LocalDate.of(2023, 6, 15)),
            started.map { LocalDate.ofEpochDay((it as SwipeFilter.AllMediaBefore).epochDay) },
        )
    }

    @Test
    fun swipeAndAlbumReadsCanRetryAfterTheLibraryBecomesAvailable() {
        var countCalls = 0
        var folderCalls = 0
        val flaky = object : MediaRepository by media {
            override suspend fun count() = if (countCalls++ == 0) error("Library unavailable") else media.count()
            override suspend fun albums() = if (folderCalls++ == 0) error("Folders unavailable") else media.albums()
        }
        composeRule.setContent {
            TidyTheme { SwipeHomeScreen(flaky, db.deck(), settings, FakeThumbnailLoader(), onStart = { started += it }) }
        }
        fun await(label: String) {
            composeRule.waitUntil(5_000) { composeRule.onAllNodes(hasText(label)).fetchSemanticsNodes().isNotEmpty() }
        }
        await("Try Again")
        composeRule.onNodeWithText("Try Again").performClick()
        await("2 of 6 reviewed")
        composeRule.onNodeWithText("Specific Album").performScrollTo().performClick()
        await("Try Again")
        composeRule.onNodeWithText("Try Again").assertIsDisplayed().performClick()
        await("Trips")
        composeRule.onNodeWithText("Trips").performClick()
        assertEquals(listOf<SwipeFilter>(SwipeFilter.Album("Pictures/Trips/")), started)
    }

    @Test
    fun folderSheetSearchesByNameAndPath() {
        show()
        composeRule.onNodeWithText("Specific Album").performScrollTo().performClick()
        composeRule.waitUntil(5_000) { composeRule.onAllNodes(hasText("Trips")).fetchSemanticsNodes().isNotEmpty() }
        composeRule.onNodeWithText("Camera").assertExists()
        composeRule.onNodeWithText("Search").performTextInput("zzz")
        composeRule.onNodeWithText("Try a different search term.").assertExists()
        composeRule.onNodeWithText("zzz").performTextReplacement("pictures/t")
        composeRule.onNodeWithText("Camera").assertDoesNotExist()
        composeRule.onNodeWithText("Trips").performClick()
        assertEquals(listOf<SwipeFilter>(SwipeFilter.Album("Pictures/Trips/")), started)
        assertEquals("album.Pictures/Trips/", started.single().deckKey)
    }
}
