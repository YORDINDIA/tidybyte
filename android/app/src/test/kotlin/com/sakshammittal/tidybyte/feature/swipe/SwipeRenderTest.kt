package com.sakshammittal.tidybyte.feature.swipe

import android.graphics.Bitmap
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sakshammittal.tidybyte.R
import com.sakshammittal.tidybyte.core.data.prefs.AppSettings
import com.sakshammittal.tidybyte.core.designsystem.theme.Appearance
import com.sakshammittal.tidybyte.core.designsystem.theme.TidyTheme
import com.sakshammittal.tidybyte.core.media.api.SwipeFilter
import com.sakshammittal.tidybyte.feature.swipe.deck.DeckCard
import com.sakshammittal.tidybyte.feature.swipe.deck.DeckHarness
import com.sakshammittal.tidybyte.feature.swipe.deck.topCard
import com.sakshammittal.tidybyte.feature.swipe.home.AlbumPickerSheet
import com.sakshammittal.tidybyte.feature.swipe.home.DateCutoffSheet
import com.sakshammittal.tidybyte.feature.swipe.home.SwipeHomeScreen
import com.sakshammittal.tidybyte.feature.swipe.session.DeckPreviewScreen
import com.sakshammittal.tidybyte.fakes.FakeMediaRepository
import com.sakshammittal.tidybyte.fakes.mediaItem
import androidx.room.Room
import com.sakshammittal.tidybyte.core.data.db.TidyDatabase
import com.sakshammittal.tidybyte.fakes.FakeThumbnailLoader
import java.io.File
import java.time.LocalDate
import kotlin.math.abs
import kotlinx.coroutines.flow.flowOf
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog

/**
 * Every swipe screen state in light, dark, Arabic and 200 % font, with layout checks: the card and the button
 * row are centered, and no button leaves the screen. With `TIDY_SCREENSHOTS=/abs/dir` it also writes PNGs for
 * a visual check (stamps at full drag, contrast).
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [30], qualifiers = "w412dp-h915dp-xhdpi")
class SwipeRenderTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val outDir: File? = System.getenv("TIDY_SCREENSHOTS")?.let(::File)?.also { it.mkdirs() }
    private val context = ApplicationProvider.getApplicationContext<android.content.Context>()
    private val colors = listOf(0xFF6B8E5A, 0xFF3E6B8A, 0xFFB07A4F).map { it.toInt() }
    private val items = listOf(
        mediaItem(1, isFavorite = true),
        mediaItem(2, mimeType = "video/mp4"),
        mediaItem(3),
        mediaItem(4),
    )

    private fun save(name: String, node: SemanticsNodeInteraction = composeRule.onRoot()) {
        val dir = outDir ?: return
        composeRule.waitForIdle()
        val bitmap = node.captureToImage().asAndroidBitmap()
        File(dir, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    /** A sheet lives in its own dialog window, which `captureToImage` does not reach: draw its decor view. */
    private fun saveSheet(name: String) {
        val dir = outDir ?: return
        composeRule.waitForIdle()
        val view = ShadowDialog.getLatestDialog().window!!.decorView
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888).also { view.draw(android.graphics.Canvas(it)) }
        File(dir, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun renderDeck(name: String, appearance: Appearance) {
        val harness = DeckHarness(items)
        harness.fake.thumbnail = { item -> Bitmap.createBitmap(40, 30, Bitmap.Config.ARGB_8888).apply { eraseColor(colors[(item.id % 3).toInt()]) }.asImageBitmap() }
        composeRule.setContent {
            TidyTheme(appearance) {
                harness.Deck(reviewReason = "Blurry", cardFor = { DeckCard(it, isBurst = it.id == 1L, isMotionPhoto = it.id == 1L) }, onPlayMotion = {})
            }
        }
        composeRule.waitForIdle()
        val root = composeRule.onRoot().fetchSemanticsNode().boundsInRoot
        val card = composeRule.topCard().fetchSemanticsNode().boundsInRoot
        assertTrue("$name card gutters ${card.left} / ${root.right - card.right}", abs(card.left - (root.right - card.right)) <= 1f)
        val names = listOf(R.string.delete_2, R.string.skip, R.string.undo, R.string.add_to_album, R.string.keep_2).map(context::getString)
        val buttons = names.map { composeRule.onNodeWithContentDescription(it).fetchSemanticsNode().boundsInRoot }
        val left = buttons.minOf { it.left }
        val right = buttons.maxOf { it.right }
        assertTrue("$name button row ${left} / ${root.right - right}", abs(left - (root.right - right)) <= 1f)
        assertTrue("$name buttons inside the screen", left >= 0f && right <= root.right && buttons.all { it.bottom <= root.bottom })
        save("deck_$name")
        // 0.4 card widths is past 150 dp: each stamp at full opacity and full rotation. The layout width, as the
        // tilted card's bounds are wider. Files are named by drag direction: right, then left.
        val cardWidth = composeRule.topCard().fetchSemanticsNode().size.width.toFloat()
        composeRule.topCard().performTouchInput { down(center); moveBy(Offset(cardWidth * 0.4f, 0f)) }
        save("deck_${name}_drag_right")
        composeRule.topCard().performTouchInput { moveBy(Offset(-cardWidth * 0.8f, 0f)) }
        save("deck_${name}_drag_left")
        composeRule.topCard().performTouchInput { up() }
    }

    @Test fun deckLight() = renderDeck("light", Appearance.Light)

    @Test fun deckDark() = renderDeck("dark", Appearance.Dark)

    @Test @Config(qualifiers = "+ar") fun deckArabic() = renderDeck("ar", Appearance.System)

    @Test @Config(fontScale = 2f) fun deckLargeFont() = renderDeck("font200", Appearance.Light)

    private fun renderHome(name: String, appearance: Appearance) {
        val db = Room.inMemoryDatabaseBuilder(context, TidyDatabase::class.java).build()
        composeRule.setContent {
            TidyTheme(appearance) { SwipeHomeScreen(FakeMediaRepository(items), db.deck(), flowOf(AppSettings()), FakeThumbnailLoader(), onStart = {}) }
        }
        composeRule.waitUntil(5_000) { composeRule.onAllNodes(hasText("4", substring = false)).fetchSemanticsNodes().isNotEmpty() }
        save("home_$name")
        db.close()
    }

    @Test fun homeLight() = renderHome("light", Appearance.Light)

    @Test fun homeDark() = renderHome("dark", Appearance.Dark)

    @Test @Config(qualifiers = "+ar") fun homeArabic() = renderHome("ar", Appearance.System)

    @Test @Config(fontScale = 2f) fun homeLargeFont() = renderHome("font200", Appearance.Light)

    private fun renderSheets(name: String, appearance: Appearance) {
        val media = FakeMediaRepository(
            listOf(mediaItem(1), mediaItem(5, relativePath = "Pictures/Trips/"), mediaItem(6, relativePath = "Pictures/Screenshots/")),
        )
        var albums by mutableStateOf(false)
        composeRule.setContent {
            TidyTheme(appearance) {
                if (albums) AlbumPickerSheet(media, FakeThumbnailLoader(), onDismiss = {}, onPick = {})
                else DateCutoffSheet(LocalDate.of(2026, 12, 5), onDismiss = {}, onStart = {})
            }
        }
        composeRule.waitForIdle()
        saveSheet("sheet_date_$name")
        // At 200 % font the calendar pushes Start below the fold; the sheet scrolls to it.
        composeRule.onNodeWithText(context.getString(R.string.start)).performScrollTo().assertIsDisplayed()
        composeRule.runOnIdle { albums = true }
        composeRule.waitUntil(5_000) { composeRule.onAllNodes(hasText("Trips")).fetchSemanticsNodes().isNotEmpty() }
        saveSheet("sheet_album_$name")
    }

    @Test fun sheetsLight() = renderSheets("light", Appearance.Light)

    @Test fun sheetsDark() = renderSheets("dark", Appearance.Dark)

    @Test @Config(qualifiers = "+ar") fun sheetsArabic() = renderSheets("ar", Appearance.System)

    @Test @Config(fontScale = 2f) fun sheetsLargeFont() = renderSheets("font200", Appearance.Light)

    @Test
    fun previewStates() {
        val db = Room.inMemoryDatabaseBuilder(context, TidyDatabase::class.java).build()
        var filter by mutableStateOf<SwipeFilter>(SwipeFilter.WorstShots)
        composeRule.setContent {
            TidyTheme { DeckPreviewScreen(filter, FakeMediaRepository(emptyList()), db.deck(), flowOf(AppSettings()), FakeThumbnailLoader(), onExit = {}) }
        }
        save("preview_worst_shots")
        composeRule.runOnIdle { filter = SwipeFilter.Screenshots }
        composeRule.waitUntil(5_000) { composeRule.onAllNodes(hasText(context.getString(R.string.all_caught_up))).fetchSemanticsNodes().isNotEmpty() }
        save("preview_empty")
        db.close()
    }
}
