package com.sakshammittal.tidybyte.app

import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sakshammittal.tidybyte.R
import com.sakshammittal.tidybyte.app.navigation.SessionGate
import com.sakshammittal.tidybyte.app.navigation.rememberNavigator
import com.sakshammittal.tidybyte.core.data.prefs.AppSettings
import com.sakshammittal.tidybyte.core.data.prefs.PrefKeys
import com.sakshammittal.tidybyte.core.designsystem.theme.TidyTheme
import com.sakshammittal.tidybyte.fakes.FakeAnalysisEngine
import com.sakshammittal.tidybyte.fakes.FakeGooglePhotosBackend
import com.sakshammittal.tidybyte.feature.googlephotos.GooglePhotosViewModel
import com.sakshammittal.tidybyte.feature.googlephotos.MediaSource
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The backend holds one Google account for the app, so Cleanup and Storage show one Google Photos state: signed in on
 * one tab is signed in on the other (iOS `GooglePhotosViewModel.shared`).
 */
@RunWith(AndroidJUnit4::class)
class SharedGooglePhotosTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val container get() = ApplicationProvider.getApplicationContext<TidyApplication>().container

    private fun text(id: Int) = composeRule.activity.getString(id)

    private fun tab(label: Int) =
        composeRule.onNode(hasText(text(label)) and SemanticsMatcher.keyIsDefined(SemanticsProperties.Selected))

    @After
    fun tearDown() = runBlocking { container.preferences.set(PrefKeys.mediaSource, null) }

    @Test
    fun aSignInOnCleanupShowsOnStorage() {
        runBlocking { container.preferences.set(PrefKeys.mediaSource, MediaSource.GooglePhotos.name) }
        val photos = GooglePhotosViewModel(FakeGooglePhotosBackend(), FakeAnalysisEngine(), flowOf(AppSettings()))
        composeRule.setContent {
            CompositionLocalProvider(LocalAppContainer provides container) {
                TidyTheme { RootScaffold(rememberNavigator(SessionGate()), googlePhotos = photos) }
            }
        }

        tab(R.string.cleanup).performClick()
        composeRule.onNodeWithText(text(R.string.sign_in_with_google)).performClick()
        composeRule.onNodeWithText(text(R.string.pick_photos_to_scan)).assertIsDisplayed()

        tab(R.string.storage).performClick()
        composeRule.onNodeWithText(text(R.string.pick_photos_to_scan)).assertIsDisplayed()
        composeRule.onAllNodesWithText(text(R.string.sign_in_with_google)).assertCountEquals(0)
    }
}
