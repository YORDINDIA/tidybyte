package com.sakshammittal.tidybyte.app

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.sakshammittal.tidybyte.app.navigation.DeepLink
import com.sakshammittal.tidybyte.app.navigation.SessionGate
import com.sakshammittal.tidybyte.app.navigation.rememberNavigator
import com.sakshammittal.tidybyte.core.data.prefs.AppSettings
import com.sakshammittal.tidybyte.core.designsystem.theme.Appearance
import com.sakshammittal.tidybyte.core.designsystem.theme.TidyTheme
import com.sakshammittal.tidybyte.feature.access.AccessGateState
import com.sakshammittal.tidybyte.feature.access.rememberAccessGate
import com.sakshammittal.tidybyte.feature.onboarding.OnboardingScreen
import com.sakshammittal.tidybyte.feature.swipe.deck.SwipeGesturePreview
import com.sakshammittal.tidybyte.feature.swipe.deck.reduceSwipeMotion
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow

// AppCompatActivity, not ComponentActivity: per-app language on API 30-32 needs it.
class MainActivity : AppCompatActivity() {
    // Conflated: a link that arrives before the first composition waits for it; a newer link replaces an unread one.
    private val links = Channel<DeepLink>(Channel.CONFLATED)
    private val linkFlow = links.receiveAsFlow()

    override fun onCreate(savedInstanceState: Bundle?) {
        // A transparent navigation bar scrim: with 3-button navigation the app's bottom bar shows under the buttons
        // instead of a second, lighter band (W0 closing check on API 30).
        enableEdgeToEdge(navigationBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT))
        // auto() keeps contrast enforcement on, so 3-button navigation draws a second band (Wave 1 QA, tb30).
        window.isNavigationBarContrastEnforced = false
        super.onCreate(savedInstanceState)
        val container = (application as TidyApplication).container
        container.consent.attach(this)
        // On a restore the saved back stacks already show where the launch link led.
        if (savedInstanceState == null) offer(intent)
        setContent {
            CompositionLocalProvider(LocalAppContainer provides container) {
                // Only what the root reads: a write to any other preference (one per swipe mark) must not recompose it.
                val rootFlow = remember(container) { container.preferences.settings.map(::RootSettings).distinctUntilChanged() }
                val settings = rootFlow.collectAsStateWithLifecycle(null).value
                val onboarded = settings?.onboarded == true
                val access = rememberAccessGate(container.access, container.media, container.preferences, onboarded = onboarded)
                when {
                    // The first DataStore read: one blank frame, not a flash of onboarding.
                    settings == null -> Unit
                    // Links wait in the channel until TidyApp collects them.
                    !onboarded -> TidyTheme(settings.appearance) {
                        OnboardingScreen(
                            container.access, access.request, container.preferences, container.appScope, onDone = {},
                            gesturePreview = { SwipeGesturePreview(reduced = reduceSwipeMotion(settings.reduceSwipeMotion, LocalContext.current)) },
                        )
                    }
                    else -> TidyApp(container.gate, linkFlow, access, settings.appearance)
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        (application as TidyApplication).container.onResume()
    }

    override fun onStop() {
        super.onStop()
        (application as TidyApplication).container.onStop()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        offer(intent)
    }

    private fun offer(intent: Intent?) {
        DeepLink.parse(intent?.dataString)?.let(links::trySend)
    }
}

/** The preferences the root reads. */
private data class RootSettings(val onboarded: Boolean, val appearance: Appearance, val reduceSwipeMotion: Boolean?) {
    constructor(s: AppSettings) : this(s.hasCompletedOnboarding, appearanceOf(s.appAppearancePreference), s.reduceSwipeMotion)
}

/** Settings > Appearance: `appAppearancePreference` (system, light, dark) as the theme's [Appearance]. */
internal fun appearanceOf(preference: String): Appearance = when (preference) {
    "light" -> Appearance.Light
    "dark" -> Appearance.Dark
    else -> Appearance.System
}

/** The theme and the tab shell. Each link from [links] goes through the navigator, so the session gate applies. */
@Composable
fun TidyApp(
    gate: SessionGate = SessionGate(),
    links: Flow<DeepLink> = emptyFlow(),
    access: AccessGateState? = null,
    appearance: Appearance = Appearance.System,
) {
    TidyTheme(appearance) {
        val navigator = rememberNavigator(gate)
        LaunchedEffect(navigator, links) { links.collect(navigator::handle) }
        RootScaffold(navigator, access = access)
    }
}
