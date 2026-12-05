package com.sakshammittal.tidybyte.feature.swipe.album

import android.content.Context
import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.material3.Surface
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sakshammittal.tidybyte.R
import com.sakshammittal.tidybyte.core.data.db.MoveState
import com.sakshammittal.tidybyte.core.designsystem.theme.Appearance
import com.sakshammittal.tidybyte.core.designsystem.theme.TidyTheme
import com.sakshammittal.tidybyte.core.media.api.Album
import com.sakshammittal.tidybyte.core.media.api.DeckDecision
import com.sakshammittal.tidybyte.core.media.api.MediaItem
import com.sakshammittal.tidybyte.core.media.api.SwipeDecision
import com.sakshammittal.tidybyte.core.media.api.SwipeFilter
import com.sakshammittal.tidybyte.core.media.api.deckKey
import com.sakshammittal.tidybyte.fakes.FakeMediaMutations.Call
import com.sakshammittal.tidybyte.fakes.mediaItem
import com.sakshammittal.tidybyte.feature.swipe.deck.DeckAction
import com.sakshammittal.tidybyte.feature.swipe.session.SessionHarness
import com.sakshammittal.tidybyte.feature.swipe.session.swipe
import com.sakshammittal.tidybyte.feature.swipe.session.top
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** AND-17: the swipe album picker (PRD §2.6), its rules, its screen and its ViewModel side (SAFE-14, SWIPE-06). */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [30], qualifiers = "w412dp-h915dp-xhdpi")
class AlbumPickerTest {
    @get:Rule val composeRule = createAndroidComposeRule<ComponentActivity>()
    @get:Rule val temp = TemporaryFolder()

    private val outDir: File? = System.getenv("TIDY_SCREENSHOTS")?.let(::File)?.also { it.mkdirs() }
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val camera = mediaItem(1)
    private val folders = listOf("Pictures/Family/", "Pictures/Receipts/", "Pictures/Trips/")
    private lateinit var h: SessionHarness

    @Before fun setUp() = Dispatchers.setMain(StandardTestDispatcher())

    @After fun tearDown() {
        if (::h.isInitialized) h.close()
        Dispatchers.resetMain()
    }

    private fun text(id: Int, vararg args: Any) = context.getString(id, *args)

    // The rules

    @Test
    fun onlyDirectPicturesFoldersShowSortedByNameQueuedTargetsIncluded() {
        val albums = listOf(
            Album("Pictures/Trips/", "Trips", 3, "k1"),
            Album("DCIM/Camera/", "Camera", 9, "k2"),
            Album("Pictures/Trips/Rome/", "Rome", 1, "k3"),
            Album("Pictures/family/", "family", 2, "k4"),
            Album("Pictures/", "Pictures", 1, "k5"),
            Album("Pictures/New/", "New", 0, null, pendingOnly = true),
        )
        assertEquals(listOf("Pictures/family/", "Pictures/New/", "Pictures/Trips/"), picturesFolders(albums))
    }

    @Test
    fun aNewAlbumNameIsNotEmptyHasNoSlashAndNoLeadingPeriod() {
        assertFalse(isValidAlbumName(""))
        assertFalse(isValidAlbumName("   "))
        assertFalse(isValidAlbumName("a/b"))
        assertFalse(isValidAlbumName(".hidden"))
        assertFalse(isValidAlbumName("  .hidden"))
        assertTrue(isValidAlbumName("Trip 2024"))
        assertTrue(isValidAlbumName("v1.2"))
        assertEquals("Pictures/Trip 2024/", newAlbumPath("  Trip 2024 ", folders))
        // An existing folder with the same name takes the pick, so no second folder appears.
        assertEquals("Pictures/Trips/", newAlbumPath("trips", folders))
    }

    @Test
    fun theChatWarningNamesTheAppForDefaultBucketsAndForTheUsersChoice() {
        assertEquals("WhatsApp", chatApp(mediaItem(1, relativePath = "Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Images/"), null))
        assertEquals("WhatsApp Business", chatApp(mediaItem(2, relativePath = "Pictures/WhatsApp Business Images/"), null))
        assertEquals("Telegram", chatApp(mediaItem(3, relativePath = "Pictures/Telegram/"), null))
        assertEquals("WeChat", chatApp(mediaItem(4, relativePath = "Pictures/WeiXin/"), null))
        assertNull(chatApp(camera, null))
        // The user's chatAlbumIDs replace the default list.
        assertNull(chatApp(mediaItem(5, relativePath = "Pictures/Telegram/"), setOf("Pictures/Signal/")))
        assertEquals("Signal", chatApp(mediaItem(6, relativePath = "Pictures/Signal/"), setOf("Pictures/Signal/")))
        // A chosen folder that is not a known chat app shows its own name.
        assertEquals("Chats", chatApp(mediaItem(7, relativePath = "Download/Chats/"), setOf("Download/Chats/")))
    }

    // The screen

    private fun show(
        item: MediaItem = camera,
        list: List<String>? = folders,
        recents: List<String> = emptyList(),
        partial: Boolean = false,
        appearance: Appearance = Appearance.System,
        picks: MutableList<String> = mutableListOf(),
        keeps: MutableList<Unit> = mutableListOf(),
    ) {
        composeRule.setContent {
            TidyTheme(appearance) {
                Surface { AlbumPickerContent(item, list, recents, null, partial, onPick = { picks += it }, onKeepWithoutAlbum = { keeps += Unit }) }
            }
        }
    }

    private fun count(text: String) = composeRule.onAllNodes(hasText(text)).fetchSemanticsNodes().size

    private fun save(name: String) {
        val dir = outDir ?: return
        composeRule.waitForIdle()
        val bitmap = composeRule.onRoot().captureToImage().asAndroidBitmap()
        File(dir, "album_$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun renders(name: String, appearance: Appearance) {
        show(item = mediaItem(9, relativePath = "Pictures/WhatsApp/"), recents = listOf("Pictures/Trips/"), partial = true, appearance = appearance)
        composeRule.onNodeWithText(text(R.string.add_to_album)).assertIsDisplayed()
        composeRule.onNodeWithText(text(R.string.swipe_album_chat_warning, "WhatsApp")).assertIsDisplayed()
        composeRule.onNodeWithText(text(R.string.swipe_album_partial)).assertIsDisplayed()
        composeRule.onNodeWithText(text(R.string.recent)).assertIsDisplayed()
        // The list shrinks before the button: Keep Without Album stays on screen at every text size.
        composeRule.onNodeWithText(text(R.string.keep_without_album)).assertIsDisplayed()
        save(name)
    }

    @Test fun rendersLight() = renders("light", Appearance.Light)

    @Test fun rendersDark() = renders("dark", Appearance.Dark)

    @Test @Config(qualifiers = "+ar") fun rendersArabic() = renders("ar", Appearance.System)

    @Test @Config(fontScale = 2f) fun rendersLargeFont() = renders("font200", Appearance.Light)

    @Test
    fun recentsComeFirstThenEveryFolderWithItsPath() {
        val picks = mutableListOf<String>()
        show(recents = listOf("Pictures/Trips/", "Pictures/Old/"), picks = picks)
        assertEquals(2, count("Trips"))
        assertEquals(1, count("Old"))
        assertEquals(2, count("Pictures/Trips"))
        composeRule.onNodeWithText("Old").performClick()
        composeRule.onNodeWithText("Receipts").performClick()
        composeRule.runOnIdle { assertEquals(listOf("Pictures/Old/", "Pictures/Receipts/"), picks) }
    }

    @Test
    fun searchFiltersTheFoldersAndHidesTheRecents() {
        show(recents = listOf("Pictures/Trips/"))
        composeRule.onNode(hasSetTextAction() and hasText(text(R.string.search))).performTextInput("rec")
        composeRule.onNodeWithText("Receipts").assertIsDisplayed()
        assertEquals(0, count("Trips"))
        assertEquals(0, count(text(R.string.recent)))
        composeRule.onNode(hasSetTextAction() and hasText("rec")).performTextReplacement("zzz")
        composeRule.onNodeWithText(text(R.string.try_a_different_search_term)).assertIsDisplayed()
    }

    @Test
    fun noFoldersShowsTheEmptyState() {
        show(list = emptyList())
        composeRule.onNodeWithText(text(R.string.no_albums_with_photos_were_found)).assertIsDisplayed()
    }

    @Test
    fun newAlbumChecksTheNameThenPicksItsPicturesPath() {
        val picks = mutableListOf<String>()
        show(picks = picks)
        composeRule.onNodeWithText(text(R.string.new_album)).performClick()
        composeRule.onNodeWithText(text(R.string.create)).assertIsNotEnabled()
        val field = composeRule.onNode(hasSetTextAction() and hasText(text(R.string.album_name)))
        field.performTextInput(".secret")
        composeRule.onNodeWithText(text(R.string.swipe_album_name_rule)).assertIsDisplayed()
        composeRule.onNodeWithText(text(R.string.create)).assertIsNotEnabled()
        composeRule.onNode(hasSetTextAction() and hasText(".secret")).performTextReplacement("a/b")
        composeRule.onNodeWithText(text(R.string.create)).assertIsNotEnabled()
        composeRule.onNode(hasSetTextAction() and hasText("a/b")).performTextReplacement("Tokyo")
        assertEquals(0, count(text(R.string.swipe_album_name_rule)))
        composeRule.onNodeWithText(text(R.string.create)).assertIsEnabled().performClick()
        composeRule.runOnIdle { assertEquals(listOf("Pictures/Tokyo/"), picks) }
    }

    @Test
    fun keepWithoutAlbumCallsItsAction() {
        val keeps = mutableListOf<Unit>()
        show(keeps = keeps)
        composeRule.onNodeWithText(text(R.string.keep_without_album)).performClick()
        composeRule.runOnIdle { assertEquals(1, keeps.size) }
    }

    // The ViewModel side

    private fun TestScope.session() = SessionHarness(backgroundScope, (1L..7L).map { mediaItem(it, dateTakenMs = (10 - it) * 1000) }, temp.newFolder())
        .also { h = it }

    @Test
    fun recentsAreNewestFirstWithoutDuplicatesAndCappedAtFive() = runTest {
        val vm = session().started()
        listOf("Pictures/A/", "Pictures/B/", "Pictures/C/", "Pictures/D/", "Pictures/E/", "Pictures/F/", "Pictures/b/").forEach { path ->
            vm.decide(vm.top, DeckAction.Album)
            vm.pickAlbum(path)!!.join()
            // The next pick reads the saved list.
            vm.settings.first { it?.recentAlbumIds?.firstOrNull() == path }
        }
        val recents = h.preferences.settings.first().recentAlbumIds
        assertEquals(listOf("Pictures/b/", "Pictures/F/", "Pictures/E/", "Pictures/D/", "Pictures/C/"), recents)
    }

    @Test
    fun keepWithoutAlbumCountsAsAKeep() = runTest {
        val vm = session().started()
        val item = vm.top
        vm.decide(item, DeckAction.Album)
        vm.keepWithoutAlbum()!!.join()
        assertNull(vm.albumFor)
        assertEquals(1, vm.stats.kept)
        assertEquals(0, vm.stats.filed)
        assertEquals(SwipeDecision.Kept, h.record(item.key)!!.decision)
        assertEquals(DeckDecision.Keep, h.deck.decisions(SwipeFilter.AllMedia.deckKey!!).single().decision)
        assertNull(h.moves.get(item.key))
    }

    @Test
    fun safe14_aPickOnlyQueuesAMoveAndWritesNothingBeforeTheEnd() = runTest {
        val vm = session().started()
        val item = vm.top
        vm.decide(item, DeckAction.Album)
        vm.pickAlbum("Pictures/Trips/")!!.join()
        assertEquals(MoveState.Queued, h.moves.get(item.key)!!.state)
        assertEquals("Pictures/Trips/", h.moves.get(item.key)!!.toRelativePath)
        assertEquals(1, vm.stats.filed)
        assertTrue(h.mutations.calls.isEmpty())
        // Any exit applies the session's moves, once.
        vm.requestExit()
        vm.idle()
        testScheduler.advanceUntilIdle()
        assertEquals(1, h.mutations.calls.filterIsInstance<Call.ApplyMoves>().size)
        assertTrue(h.mutations.calls.none { it is Call.Trash })
    }

    @Test
    fun swipe06_undoWaitsWhileThePickerIsOpen() = runTest {
        val vm = session().started()
        vm.swipe(DeckAction.Keep)
        vm.decide(vm.top, DeckAction.Album)
        assertFalse(vm.canUndo)
        assertNull(vm.undo())
        vm.dismissAlbum()
        assertTrue(vm.canUndo)
    }
}
