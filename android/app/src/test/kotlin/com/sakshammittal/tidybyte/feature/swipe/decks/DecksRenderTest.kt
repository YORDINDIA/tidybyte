package com.sakshammittal.tidybyte.feature.swipe.decks

import android.content.Context
import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sakshammittal.tidybyte.R
import com.sakshammittal.tidybyte.app.localization.scanComposed
import com.sakshammittal.tidybyte.core.designsystem.theme.Appearance
import com.sakshammittal.tidybyte.core.designsystem.theme.TidyTheme
import com.sakshammittal.tidybyte.core.media.api.MediaItem
import com.sakshammittal.tidybyte.core.media.api.MediaQuery
import com.sakshammittal.tidybyte.core.media.api.MediaRepository
import com.sakshammittal.tidybyte.core.media.api.SwipeFilter
import com.sakshammittal.tidybyte.fakes.FakeThumbnailLoader
import com.sakshammittal.tidybyte.fakes.mediaItem
import com.sakshammittal.tidybyte.feature.swipe.session.SessionHarness
import com.sakshammittal.tidybyte.feature.swipe.session.SwipeSession
import com.sakshammittal.tidybyte.feature.swipe.session.SwipeSessionViewModel
import com.sakshammittal.tidybyte.feature.swipe.session.awaitMain
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The Worst Shots and Largest First states on the real session screen (AND-20, PRD §2.11, §2.12): the scan ring, the
 * library-changed notice with Try Again, the deck, and the loading spinner. Each in light, dark, Arabic and 200 %
 * font. With `TIDY_SCREENSHOTS=/abs/dir` it also writes PNGs.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [30], qualifiers = "w412dp-h915dp-xhdpi")
class DecksRenderTest {
    @get:Rule val composeRule = createAndroidComposeRule<ComponentActivity>()
    @get:Rule val temp = TemporaryFolder()

    private val outDir: File? = System.getenv("TIDY_SCREENSHOTS")?.let(::File)?.also { it.mkdirs() }
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val library = (1L..4L).map { mediaItem(it, dateTakenMs = (10 - it) * 1000) }
    private val scope = CoroutineScope(SupervisorJob())
    private val harnesses = mutableListOf<SessionHarness>()
    private val sessions = mutableListOf<SwipeSessionViewModel>()
    private val loader = FakeThumbnailLoader(thumbnail = { Bitmap.createBitmap(40, 30, Bitmap.Config.ARGB_8888).apply { eraseColor(0xFF3E6B8A.toInt()) }.asImageBitmap() })

    /** One screen under test: its ViewModel, and the media the screen reads for its sheets. */
    private class Screen(val vm: SwipeSessionViewModel, val media: MediaRepository)

    @After fun tearDown() {
        sessions.forEach { it.viewModelScope.cancel() }
        scope.cancel()
        harnesses.forEach { it.close() }
    }

    private fun text(id: Int, vararg args: Any) = context.getString(id, *args)

    private fun save(name: String) {
        val dir = outDir ?: return
        composeRule.waitForIdle()
        val bitmap = composeRule.onRoot().captureToImage().asAndroidBitmap()
        File(dir, "decks_$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    /** A session over [items]. [gate] holds the library query until it completes, so the spinner shows. */
    private fun session(items: List<MediaItem>, filter: SwipeFilter, scanner: WorstShotsScanner? = null, gate: CompletableDeferred<Unit>? = null): Screen {
        val harness = SessionHarness(scope, items, temp.newFolder()).also { harnesses += it }
        val media = if (gate == null) harness.media else GatedMedia(harness.media, gate)
        val vm = harness.session(filter, worstShots = scanner, media = media).also { sessions += it }
        return Screen(vm, media)
    }

    /** Mounts the session screen. Each phase swaps [current] for the next screen. */
    private fun mount(appearance: Appearance): MutableState<Screen?> {
        val current = mutableStateOf<Screen?>(null)
        composeRule.setContent {
            TidyTheme(appearance) {
                current.value?.let { SwipeSession(it.vm, it.media, loader, onExit = {}) }
            }
        }
        return current
    }

    private fun showing(current: MutableState<Screen?>, screen: Screen) {
        composeRule.runOnIdle { current.value = screen }
    }

    private fun progress(expected: ProgressBarRangeInfo) =
        composeRule.onNode(SemanticsMatcher.expectValue(SemanticsProperties.ProgressBarRangeInfo, expected), useUnmergedTree = true)

    private fun renderStates(name: String, appearance: Appearance, scale: Float) {
        val current = mount(appearance)

        // Worst Shots scanning: the analyzer waits, so the ring shows the first progress report (0 of 4).
        val release = CompletableDeferred<Unit>()
        val scanning = session(library, SwipeFilter.WorstShots, WorstShotsScanner(null) { release.await(); PhotoScore(0.1f, utility = false) })
        showing(current, scanning)
        composeRule.awaitMain { scanning.vm.analysisProgress != null }
        progress(ProgressBarRangeInfo(0f, 0f..1f)).assertIsDisplayed()
        save("worst_scanning_$name")

        release.complete(Unit)
        composeRule.awaitMain { scanning.vm.upcoming != null && scanning.vm.settings.value != null }
        composeRule.onNodeWithText(text(R.string.n_of_n, 1, 4)).assertIsDisplayed()
        save("worst_deck_$name")

        // The first photo to score changes the library, as a MediaStore observer would during a scan. The notice
        // shows, and Try Again scores the library again.
        val harness = SessionHarness(scope, library, temp.newFolder()).also { harnesses += it }
        val changed = AtomicBoolean(false)
        val calls = AtomicInteger(0)
        val scanner = WorstShotsScanner(null) {
            calls.incrementAndGet()
            if (changed.compareAndSet(false, true)) harness.media.emitChange()
            PhotoScore(0.1f, utility = false)
        }
        val notice = harness.session(SwipeFilter.WorstShots, worstShots = scanner).also { sessions += it }
        showing(current, Screen(notice, harness.media))
        composeRule.awaitMain { notice.libraryChanged }
        val noticeText = text(R.string.your_library_changed_during_analysis_try_worst_shots_again)
        composeRule.onNodeWithText(noticeText).assertIsDisplayed()
        composeRule.onNodeWithText(text(R.string.try_again)).assertIsEnabled().assertHasClickAction()
        composeRule.scanComposed(scale).assertFits(mapOf(noticeText to setOf(noticeText), text(R.string.try_again) to setOf(text(R.string.try_again))))
        save("worst_changed_$name")

        val before = calls.get()
        composeRule.onNodeWithText(text(R.string.try_again)).performClick()
        composeRule.awaitMain { notice.upcoming != null && !notice.libraryChanged }
        assertTrue("Try Again must score the library again", calls.get() > before)
        composeRule.onNodeWithText(text(R.string.n_of_n, 1, 4)).assertIsDisplayed()

        // Largest First: the query holds, so the indeterminate ring shows; then the deck.
        val gate = CompletableDeferred<Unit>()
        val largest = session(library, SwipeFilter.LargestFirst, gate = gate)
        showing(current, largest)
        progress(ProgressBarRangeInfo.Indeterminate).assertIsDisplayed()
        save("largest_loading_$name")

        gate.complete(Unit)
        composeRule.awaitMain { largest.vm.upcoming != null && largest.vm.settings.value != null }
        composeRule.onNodeWithText(text(R.string.n_of_n, 1, 4)).assertIsDisplayed()
        save("largest_deck_$name")
    }

    @Test fun failedWorstShotsScanShowsRetryAndRecovers() {
        val current = mount(Appearance.Light)
        val shouldFail = AtomicBoolean(true)
        val screen = session(library, SwipeFilter.WorstShots, WorstShotsScanner(null) {
            if (shouldFail.get()) null else PhotoScore(0.1f, utility = false)
        })
        showing(current, screen)
        composeRule.awaitMain { screen.vm.analysisFailed }
        composeRule.onNodeWithText(text(R.string.something_went_wrong)).assertIsDisplayed()
        shouldFail.set(false)
        composeRule.onNodeWithText(text(R.string.try_again)).performClick()
        composeRule.awaitMain { screen.vm.upcoming?.size == 4 && screen.vm.settings.value != null }
        composeRule.onNodeWithText(text(R.string.n_of_n, 1, 4)).assertIsDisplayed()
    }

    @Test fun statesLight() = renderStates("light", Appearance.Light, 1f)

    @Test fun statesDark() = renderStates("dark", Appearance.Dark, 1f)

    @Test @Config(qualifiers = "+ar") fun statesArabic() = renderStates("ar", Appearance.System, 1f)

    @Test @Config(fontScale = 2f) fun statesLargeFont() = renderStates("font200", Appearance.Light, 2f)
}

/** Holds [query] until [gate] completes, so a test can show the loading state. Everything else is the fake. */
private class GatedMedia(private val inner: MediaRepository, private val gate: CompletableDeferred<Unit>) : MediaRepository by inner {
    override suspend fun query(query: MediaQuery): List<MediaItem> {
        gate.await()
        return inner.query(query)
    }
}
