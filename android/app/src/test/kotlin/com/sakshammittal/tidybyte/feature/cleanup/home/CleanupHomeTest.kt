package com.sakshammittal.tidybyte.feature.cleanup.home

import android.content.Context
import android.os.Looper
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isHeading
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.LayoutDirection
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sakshammittal.tidybyte.R
import com.sakshammittal.tidybyte.app.navigation.Route
import com.sakshammittal.tidybyte.core.data.prefs.AppSettings
import com.sakshammittal.tidybyte.core.data.scan.DefaultScanRepository
import com.sakshammittal.tidybyte.core.data.scan.SavedScanStore
import com.sakshammittal.tidybyte.core.designsystem.theme.Appearance
import com.sakshammittal.tidybyte.core.designsystem.theme.TidyTheme
import com.sakshammittal.tidybyte.core.designsystem.titleRes
import com.sakshammittal.tidybyte.core.media.api.CleanupTool
import com.sakshammittal.tidybyte.core.media.api.MediaItem
import com.sakshammittal.tidybyte.core.media.api.MediaQuery
import com.sakshammittal.tidybyte.core.media.api.MediaRepository
import com.sakshammittal.tidybyte.core.media.api.ToolCategory
import com.sakshammittal.tidybyte.core.platform.Formatters
import com.sakshammittal.tidybyte.core.work.snapshot.ReclaimBucketer
import com.sakshammittal.tidybyte.fakes.FakeAccessRepository
import com.sakshammittal.tidybyte.fakes.FakeMediaRepository
import com.sakshammittal.tidybyte.fakes.mediaItem
import java.io.File
import java.time.Duration
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.builtins.serializer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/** AND-22 (PRD §3): the groups, the badges and their expiry, Start here, the hero and each card's target. */
@RunWith(AndroidJUnit4::class)
class CleanupHomeTest {
    @get:Rule
    val composeRule = createComposeRule()

    @get:Rule
    val tmp = TemporaryFolder()

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val shots = (1L..3).map { mediaItem(it, "Screenshot_$it.png", "Pictures/Screenshots/", "image/png", 2_000_000) }
    private val bigVideo = mediaItem(4, "VID_4.mp4", mimeType = "video/mp4", sizeBytes = 300_000_000)
    private val motion = mediaItem(5, "PXL_5.MP.jpg", sizeBytes = 4_000_000)
    private val bigPhoto = mediaItem(6, "IMG_6.jpg", sizeBytes = 12_000_000)
    private val library = shots + listOf(bigVideo, motion, bigPhoto)
    private val media = FakeMediaRepository(library)
    private val settings = MutableStateFlow(AppSettings())
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val scans by lazy { DefaultScanRepository(appScope, SavedScanStore(File(tmp.root, "scans")), media, FakeAccessRepository()) }
    private val opened = mutableListOf<Route.Tool>()

    @After
    fun tearDown() = appScope.cancel()

    @Test
    fun badgesAreCountNoneOrNotScanned() {
        val home = CleanupHome.of(library, 10_000_000, scanned = mapOf(CleanupTool.Duplicates to 0))
        assertEquals(Badge.Count(3), home.badge(CleanupTool.Screenshots))
        assertEquals(Badge.Count(2), home.badge(CleanupTool.LargeFiles))
        assertEquals(Badge.Count(1), home.badge(CleanupTool.MotionPhotos))
        assertEquals(Badge.Count(1), home.badge(CleanupTool.VideoCompression))
        assertEquals(Badge.None, home.badge(CleanupTool.ScreenRecordings))
        assertEquals(Badge.None, home.badge(CleanupTool.Duplicates))
        assertEquals(Badge.NotScanned, home.badge(CleanupTool.Similar))
    }

    /** The Photo Compression badge counts the tool's default list: 2 MB or more, not HEIC, no motion photo or video. */
    @Test
    fun photoCompressionBadgeCountsTheToolsDefaultList() {
        val small = mediaItem(7, "IMG_7.jpg", sizeBytes = 500_000)
        val heic = mediaItem(8, "IMG_8.heic", mimeType = "image/heic", sizeBytes = 6_000_000)
        val home = CleanupHome.of(library + listOf(small, heic), 10_000_000, emptyMap())
        // The three 2 MB screenshots and the 12 MB photo.
        assertEquals(Badge.Count(4), home.badge(CleanupTool.PhotoCompression))
        assertEquals(Badge.None, CleanupHome.of(listOf(small, heic, motion, bigVideo), 10_000_000, emptyMap()).badge(CleanupTool.PhotoCompression))
    }

    /** Back from a tool after more than 5 s with no library change: the counts come back without a new library query. */
    @Test
    fun aReturnWithNoLibraryChangeDoesNotQueryAgain() {
        val vm = CleanupHomeViewModel(media, scans, settings)
        val first = appScope.launch(Dispatchers.Main.immediate) { vm.home.collect {} }
        composeRule.waitUntil(5_000) { ShadowLooper.idleMainLooper(); vm.home.value != null }
        val queries = media.queryCalls
        first.cancel()
        // Past WhileSubscribed(5_000): the upstream stops.
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(6))
        appScope.launch(Dispatchers.Main.immediate) { vm.home.collect {} }
        ShadowLooper.idleMainLooper()
        assertEquals(queries, media.queryCalls)
        // A library change still queries once.
        runBlocking { media.emitChange(removedKeys = setOf(shots[0].key)) }
        composeRule.waitUntil(5_000) { ShadowLooper.idleMainLooper(); vm.home.value?.badge(CleanupTool.Screenshots) == Badge.Count(2) }
        assertEquals(queries + 1, media.queryCalls)
    }

    /** The Chat Media badge counts the library on home; a count recorded by the tool does not set it. */
    @Test
    fun chatBadgeIsCountedFromTheLibrary() {
        val chat = library + listOf(mediaItem(7, "IMG_7.jpg", "Pictures/WhatsApp/"), mediaItem(8, "VID_8.mp4", "Pictures/Telegram/", "video/mp4"))
        assertEquals(Badge.Count(2), CleanupHome.of(chat, 10_000_000, emptyMap()).badge(CleanupTool.ChatMedia))
        assertEquals(Badge.None, CleanupHome.of(library, 10_000_000, mapOf(CleanupTool.ChatMedia to 99)).badge(CleanupTool.ChatMedia))
    }

    @Test
    fun chatBadgeCountsOnlyTheChatEntries() {
        val chat = library + listOf(mediaItem(7, "IMG_7.jpg", "Pictures/WhatsApp/"), mediaItem(8, "VID_8.mp4", "Pictures/Telegram/", "video/mp4"))
        val home = CleanupHome.of(chat, 10_000_000, emptyMap(), chatEntries = listOf("Pictures/Telegram/"))
        assertEquals(Badge.Count(1), home.badge(CleanupTool.ChatMedia))
    }

    /** The home ViewModel reads `chatAlbumIDs` (null = the defaults) and counts the chat folders of the library. */
    @Test
    fun homeViewModelCountsChatMediaFromTheChatAlbumsSetting() {
        val chatMedia = FakeMediaRepository(library + listOf(mediaItem(7, "IMG_7.jpg", "Pictures/WhatsApp/"), mediaItem(8, "VID_8.mp4", "Pictures/Telegram/", "video/mp4")))
        val vm = CleanupHomeViewModel(chatMedia, scans, settings)
        appScope.launch { vm.home.collect {} }
        composeRule.waitUntil(5_000) { ShadowLooper.idleMainLooper(); vm.home.value?.badge(CleanupTool.ChatMedia) == Badge.Count(2) }
        settings.value = AppSettings(chatAlbumIDs = setOf("Pictures/Telegram/"))
        composeRule.waitUntil(5_000) { ShadowLooper.idleMainLooper(); vm.home.value?.badge(CleanupTool.ChatMedia) == Badge.Count(1) }
    }

    /** iOS `CleanupHomeView.swift:26`: the largest count in Free Up Space, so Screenshots (Organize) is not it. */
    @Test
    fun startHereIsTheLargestFreeUpSpaceCount() {
        assertEquals(CleanupTool.LargeFiles, CleanupHome.of(library, 10_000_000, mapOf(CleanupTool.Duplicates to 1)).startHere)
        assertEquals(CleanupTool.Duplicates, CleanupHome.of(library, 10_000_000, mapOf(CleanupTool.Duplicates to 9)).startHere)
        assertNull(CleanupHome.of(shots, 10_000_000, emptyMap()).startHere)
    }

    @Test
    fun heroTotalIsTheReclaimBucketerTotal() {
        val buckets = ReclaimBucketer.buckets(library, 10_000_000)
        val home = CleanupHome.of(library, 10_000_000, emptyMap())
        assertEquals(buckets.sumOf { it.bytes }, home.reclaimBytes)
        assertEquals(buckets.sumOf { it.count }, home.reclaimItems)
        show()
        val size = Formatters.fileSize(context, home.reclaimBytes)
        val items = context.resources.getQuantityString(R.plurals.n_item, home.reclaimItems, home.reclaimItems)
        composeRule.onNode(hasContentDescription(context.getString(R.string.you_could_free_up_to_x_on_this_device_from_x, size, items)))
            .assertIsDisplayed()
    }

    @Test
    fun groupsAndCardsAreInIosOrder() {
        show()
        val order = ToolCategory.entries.flatMap { category ->
            listOf(heading(category)) + CleanupTool.entries.filter { it.category == category }.map(::card)
        }
        // positionInRoot is not clipped to the viewport, so cards below the fold count too.
        val tops = order.map { it.fetchSemanticsNode().positionInRoot.y }
        assertEquals(tops.sorted(), tops)
        assertEquals(tops.distinct(), tops)
        assertEquals(listOf(ToolCategory.FreeUpSpace, ToolCategory.Organize, ToolCategory.Shrink), ToolCategory.entries)
    }

    @Test
    fun cardsShowTheBadges() {
        show()
        card(CleanupTool.Screenshots).assert(hasText("3"))
        card(CleanupTool.ScreenRecordings).assert(hasText(context.getString(R.string.none)))
        card(CleanupTool.Duplicates).assert(hasText(context.getString(R.string.not_scanned)))
    }

    @Test
    fun startHereIsOnTheLargeFilesCardOnly() {
        show()
        val startHere = hasText(context.getString(R.string.start_here))
        card(CleanupTool.LargeFiles).assert(startHere)
        assertEquals(1, composeRule.onAllNodes(startHere).fetchSemanticsNodes().size)
    }

    /** A scan count expires on the next library generation; a derived count stays; query counts follow the epoch. */
    @Test
    fun scanCountExpiresOnALibraryChange() {
        scans.start(CleanupTool.Duplicates, "test", Int.serializer(), Int.serializer()) { recordCount(5); 5 }
        scans.recordCount(CleanupTool.TextPhotos, 4)
        composeRule.waitUntil(5_000) { scans.counts.value[CleanupTool.Duplicates] == 5 }
        show()
        card(CleanupTool.Duplicates).assert(hasText("5"))
        card(CleanupTool.Duplicates).assert(hasText(context.getString(R.string.start_here)))
        runBlocking { media.emitChange(removedKeys = setOf(shots[0].key)) }
        composeRule.waitUntil(5_000) {
            composeRule.onAllNodes(cardMatcher(CleanupTool.Screenshots) and hasText("2")).fetchSemanticsNodes().isNotEmpty()
        }
        card(CleanupTool.Duplicates).assert(hasText(context.getString(R.string.not_scanned)))
        card(CleanupTool.TextPhotos).assert(hasText("4"))
    }

    @Test
    fun thresholdChangeRecountsLargeFiles() {
        show()
        card(CleanupTool.LargeFiles).assert(hasText("2"))
        // 3 MB lets in the 4 MB motion photo.
        settings.value = AppSettings(largeFileThresholdMB = 3.0)
        composeRule.waitUntil(5_000) {
            composeRule.onAllNodes(cardMatcher(CleanupTool.LargeFiles) and hasText("3")).fetchSemanticsNodes().isNotEmpty()
        }
    }

    @Test
    fun estimateDetailsDismissWithoutStartingAToolAndSuggestionOpensTheMatchingCard() {
        show()
        val help = context.getString(R.string.cleanup_estimate_info)
        composeRule.onNode(hasContentDescription(help)).performClick()
        composeRule.onNodeWithText(help).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.close)).performClick()
        composeRule.onNodeWithText(help).assertDoesNotExist()
        assertEquals(emptyList<Route.Tool>(), opened)
        val suggested = CleanupTool.LargeFiles
        val action = context.getString(R.string.start_with_x, context.getString(suggested.titleRes))
        composeRule.onNodeWithText(action).performScrollTo().performClick()
        composeRule.runOnIdle { assertEquals(listOf(Route.Tool(suggested)), opened) }
    }

    @Test
    fun aFailedLibraryReadCanBeRetriedWithoutLeavingCleanup() {
        var failRead = true
        val failing = object : MediaRepository by media {
            override suspend fun query(query: MediaQuery): List<MediaItem> {
                if (failRead) error("test query failed")
                return media.query(query)
            }
        }
        composeRule.setContent {
            TidyTheme {
                CleanupHomeScreen(failing, scans, settings, onOpen = { opened += it })
            }
        }
        val retry = context.getString(R.string.try_again)
        composeRule.waitUntil(5_000) { composeRule.onAllNodes(hasText(retry)).fetchSemanticsNodes().isNotEmpty() }
        failRead = false
        composeRule.onNodeWithText(retry).performClick()
        composeRule.waitUntil(5_000) {
            composeRule.onAllNodes(cardMatcher(CleanupTool.LargeFiles) and hasText("2")).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText(retry).assertDoesNotExist()
    }

    @Test
    fun eachCardOpensItsTool() {
        show()
        CleanupTool.entries.forEach { card(it).performScrollTo().performClick() }
        composeRule.runOnIdle { assertEquals(CleanupTool.entries.map { Route.Tool(it) }, opened) }
    }

    /** PRD §1.3: under partial access the banner shows above the tools, and Add More Photos asks for more. */
    @Test
    fun partialAccessShowsTheBannerAndAddMorePhotosAsksForMore() {
        var asked = 0
        show(partialAccess = true, onSelectMore = { asked++ })
        composeRule.onNodeWithText(context.getString(R.string.limited_photo_access)).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.add_more_photos)).performScrollTo().performClick()
        composeRule.runOnIdle { assertEquals(1, asked) }
    }

    @Test
    fun rendersLight() {
        assertRendered(Appearance.Light)
    }

    @Test
    fun rendersDark() {
        assertRendered(Appearance.Dark)
    }

    @Test
    @Config(qualifiers = "ar")
    fun rendersRightToLeft() {
        assertEquals(LayoutDirection.Rtl, assertRendered(Appearance.System))
    }

    @Test
    @Config(fontScale = 2f)
    fun rendersAtFontScale2() {
        assertRendered(Appearance.System)
    }

    private fun assertRendered(appearance: Appearance): LayoutDirection {
        val direction = show(appearance)
        composeRule.onNodeWithText(context.getString(R.string.cleanup)).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.you_could_free), useUnmergedTree = true).assertExists()
        ToolCategory.entries.forEach { heading(it).performScrollTo().assertIsDisplayed() }
        card(CleanupTool.PhotoCompression).performScrollTo().assertIsDisplayed()
        return direction
    }

    private fun heading(category: ToolCategory) =
        composeRule.onNode(hasText(context.getString(category.titleRes)) and isHeading())

    private fun cardMatcher(tool: CleanupTool): SemanticsMatcher = hasText(context.getString(tool.titleRes)) and hasClickAction()

    private fun card(tool: CleanupTool): SemanticsNodeInteraction = composeRule.onNode(cardMatcher(tool))

    private fun show(appearance: Appearance = Appearance.System, partialAccess: Boolean = false, onSelectMore: () -> Unit = {}): LayoutDirection {
        lateinit var direction: LayoutDirection
        composeRule.setContent {
            TidyTheme(appearance) {
                direction = LocalLayoutDirection.current
                CleanupHomeScreen(media, scans, settings, onOpen = { opened += it }, partialAccess = partialAccess, onSelectMore = onSelectMore)
            }
        }
        // The badges appear once the first library query ends; Similar is never scanned here.
        composeRule.waitUntil(5_000) {
            composeRule.onAllNodes(hasText(context.getString(R.string.not_scanned))).fetchSemanticsNodes().isNotEmpty()
        }
        return direction
    }
}
