package com.sakshammittal.tidybyte.feature.googlephotos

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sakshammittal.tidybyte.R
import com.sakshammittal.tidybyte.core.designsystem.theme.Appearance
import com.sakshammittal.tidybyte.core.designsystem.theme.TidyTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Every Google Photos state, in light, dark, Arabic and a 200 % font (AND-46). */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [30], qualifiers = "w412dp-h915dp-xhdpi")
class GooglePhotosRenderTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private fun string(id: Int, vararg args: Any) = context.getString(id, *args)

    /** A compose rule takes one setContent per test, so the states change through these holders. */
    private var state by mutableStateOf(GooglePhotosState())
    private var actions by mutableStateOf(GooglePhotosActions())

    private fun mount(appearance: Appearance) {
        composeRule.setContent {
            TidyTheme(appearance) { GooglePhotosContent(state = state, onBack = {}, actions = actions) }
        }
    }

    private fun show(next: GooglePhotosState) {
        state = next
        composeRule.waitForIdle()
    }

    private fun renderAllStates(appearance: Appearance) {
        mount(appearance)
        show(GooglePhotosState())
        composeRule.onNodeWithText(string(R.string.sign_in_with_google)).assertIsDisplayed()

        show(GooglePhotosState(signedIn = true))
        composeRule.onNodeWithText(string(R.string.googlephotos_pick_photos)).assertIsDisplayed()

        show(GooglePhotosState(signedIn = true, phase = GooglePhotosPhase.WaitingForPick))
        composeRule.onNodeWithText(string(R.string.googlephotos_waiting_for_pick)).assertIsDisplayed()
        composeRule.onNodeWithText(string(R.string.cancel)).assertIsDisplayed()

        show(GooglePhotosState(signedIn = true, phase = GooglePhotosPhase.Scanning(0.4f)))
        composeRule.onNodeWithText(string(R.string.scanning)).assertIsDisplayed()

        show(sampleGooglePhotosState())
        composeRule.onNodeWithText(string(R.string.duplicates)).performScrollTo().assertIsDisplayed()
        composeRule.onNode(hasScrollAction()).performScrollToNode(hasText(string(R.string.googlephotos_keep)))
        composeRule.onNodeWithText(string(R.string.googlephotos_keep)).assertIsDisplayed()
        composeRule.onNodeWithText(string(R.string.review)).assertIsDisplayed()
    }

    @Test
    fun light() = renderAllStates(Appearance.Light)

    @Test
    fun dark() = renderAllStates(Appearance.Dark)

    @Test
    @Config(qualifiers = "+ar")
    fun arabic() = renderAllStates(Appearance.System)

    @Test
    @Config(fontScale = 2f)
    fun largeFont() = renderAllStates(Appearance.Light)

    /** The Review button opens the sheet, and Mark as Deleted calls its action. Both controls are live. */
    @Test
    fun reviewSheetOpensAndMarksDone() {
        var marked = false
        actions = GooglePhotosActions(markSelectedDone = { marked = true })
        mount(Appearance.Light)
        show(sampleGooglePhotosState())
        composeRule.onNodeWithText(string(R.string.review)).performClick()
        composeRule.onNodeWithText(string(R.string.googlephotos_review_title)).assertIsDisplayed()
        composeRule.onNodeWithText(string(R.string.mark_as_deleted)).performClick()
        assertTrue(marked)
    }
}
