package com.sakshammittal.tidybyte.app

import android.content.Context
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sakshammittal.tidybyte.R
import com.sakshammittal.tidybyte.app.navigation.Navigator
import com.sakshammittal.tidybyte.app.navigation.Route
import com.sakshammittal.tidybyte.app.navigation.SessionGate
import com.sakshammittal.tidybyte.app.navigation.rememberNavigator
import com.sakshammittal.tidybyte.core.designsystem.theme.TidyTheme
import com.sakshammittal.tidybyte.core.media.api.AccessState
import com.sakshammittal.tidybyte.core.media.api.MediaAccess
import com.sakshammittal.tidybyte.core.media.api.SwipeFilter
import com.sakshammittal.tidybyte.fakes.FakeAccessRepository
import com.sakshammittal.tidybyte.fakes.FakeMediaRepository
import com.sakshammittal.tidybyte.fakes.testPreferences
import com.sakshammittal.tidybyte.feature.access.rememberAccessGate
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith

/**
 * The empty-library pages are Swipe home states (PRD §2.12). A running session that trashes the last visible item keeps
 * its own screen, so its completion screen and Restore notice can show.
 */
@RunWith(AndroidJUnit4::class)
class SessionAccessGateTest {
    @get:Rule
    val composeRule = createComposeRule()

    @get:Rule
    val folder = TemporaryFolder()

    private val context = ApplicationProvider.getApplicationContext<TidyApplication>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var navigator: Navigator

    @After
    fun tearDown() = scope.cancel()

    private fun show() {
        val access = FakeAccessRepository(AccessState(MediaAccess.Full, canManageMedia = false, canNotify = false))
        val media = FakeMediaRepository(emptyList())
        val preferences = testPreferences(folder.root, scope)
        composeRule.setContent {
            CompositionLocalProvider(LocalAppContainer provides context.container) {
                TidyTheme {
                    val gate = rememberAccessGate(access, media, preferences, onboarded = true)
                    RootScaffold(rememberNavigator(SessionGate()).also { navigator = it }, access = gate)
                }
            }
        }
    }

    private fun noPhotosFound() = composeRule.onNodeWithText((context as Context).getString(R.string.no_photos_found))

    @Test
    fun anEmptyLibraryReplacesSwipeHomeButNotARunningSession() {
        show()
        noPhotosFound().assertIsDisplayed()

        composeRule.runOnIdle { navigator.push(Route.SwipeSession(SwipeFilter.AllMedia, null)) }
        composeRule.waitForIdle()

        noPhotosFound().assertDoesNotExist()
    }
}
