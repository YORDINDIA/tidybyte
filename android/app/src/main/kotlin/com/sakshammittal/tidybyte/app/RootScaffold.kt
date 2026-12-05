package com.sakshammittal.tidybyte.app

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.adaptive.navigationsuite.NavigationSuiteItem
import androidx.compose.material3.adaptive.navigationsuite.NavigationSuiteScaffold
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.navigation3.runtime.NavEntry
import androidx.navigation3.ui.NavDisplay
import com.sakshammittal.tidybyte.BuildConfig
import com.sakshammittal.tidybyte.R
import com.sakshammittal.tidybyte.app.navigation.Navigator
import com.sakshammittal.tidybyte.app.navigation.Route
import com.sakshammittal.tidybyte.app.navigation.Tab
import com.sakshammittal.tidybyte.app.navigation.toEntries
import com.sakshammittal.tidybyte.feature.access.AccessGateState
import com.sakshammittal.tidybyte.feature.access.AccessGated
import com.sakshammittal.tidybyte.feature.activity.ActivityPlaceholder
import com.sakshammittal.tidybyte.feature.cleanup.CleanupHomePlaceholder
import com.sakshammittal.tidybyte.feature.cleanup.CompressionHistoryPlaceholder
import com.sakshammittal.tidybyte.feature.cleanup.ToolPlaceholder
import com.sakshammittal.tidybyte.feature.googlephotos.GooglePhotosPlaceholder
import com.sakshammittal.tidybyte.feature.onboarding.OnboardingPlaceholder
import com.sakshammittal.tidybyte.feature.settings.SettingsPlaceholder
import com.sakshammittal.tidybyte.feature.storage.RecentlyDeletedPlaceholder
import com.sakshammittal.tidybyte.feature.storage.StoragePlaceholder
import com.sakshammittal.tidybyte.feature.swipe.SwipeHomePlaceholder
import com.sakshammittal.tidybyte.feature.swipe.SwipeSessionPlaceholder

@get:DrawableRes
private val Tab.icon: Int
    get() = when (this) {
        Tab.Swipe -> R.drawable.ic_tab_swipe
        Tab.Cleanup -> R.drawable.ic_auto_awesome
        Tab.Storage -> R.drawable.ic_pie_chart
        Tab.Settings -> R.drawable.ic_settings
    }

@get:StringRes
private val Tab.label: Int
    get() = when (this) {
        Tab.Swipe -> R.string.swipe
        Tab.Cleanup -> R.string.cleanup
        Tab.Storage -> R.string.storage
        Tab.Settings -> R.string.settings
    }

/**
 * The four tabs: a bar on phones, a rail on wide windows. Each tab shows its own back stack. [access] null = no
 * access gate (previews and the shell tests); the app passes its one root gate.
 */
@Composable
fun RootScaffold(navigator: Navigator, modifier: Modifier = Modifier, access: AccessGateState? = null) {
    val state = navigator.state
    NavigationSuiteScaffold(
        navigationItems = {
            Tab.entries.forEach { tab ->
                NavigationSuiteItem(
                    selected = state.selected == tab,
                    onClick = { navigator.select(tab) },
                    icon = { Icon(painterResource(tab.icon), contentDescription = null) },
                    label = { Text(stringResource(tab.label)) },
                )
            }
        },
        modifier = modifier,
    ) {
        NavDisplay(
            entries = state.toEntries { key -> NavEntry(key) { Destination(key as Route, navigator, access) } },
            onBack = navigator::pop,
        )
    }
}

/** One screen per route. Each feature story replaces its placeholder here. */
@Composable
private fun Destination(route: Route, navigator: Navigator, access: AccessGateState?) {
    val back = navigator::pop
    when (route) {
        Route.Swipe -> Gated(access, emptyLibraryPages = true) { SwipeHomePlaceholder() }
        is Route.SwipeSession -> Gated(access, emptyLibraryPages = true) { SwipeSessionPlaceholder(back) }
        Route.Cleanup -> Gated(access) { CleanupHomePlaceholder(onOpen = { navigator.push(Route.Tool(it)) }) }
        is Route.Tool -> Gated(access) {
            ToolPlaceholder(route.tool, back, onOpenHistory = { navigator.push(Route.CompressionHistory) })
        }
        Route.CompressionHistory -> CompressionHistoryPlaceholder(back)
        Route.Storage -> Gated(access) {
            StoragePlaceholder(
                onOpenActivity = { navigator.push(Route.Activity) },
                onOpenRecentlyDeleted = { navigator.push(Route.RecentlyDeleted) },
            )
        }
        Route.Activity -> ActivityPlaceholder(back)
        Route.RecentlyDeleted -> Gated(access) { RecentlyDeletedPlaceholder(back) }
        Route.Settings -> SettingsPlaceholder(
            onOpenSwipeGuide = { navigator.push(Route.Onboarding) },
            onOpenRecentlyDeleted = { navigator.push(Route.RecentlyDeleted) },
            onOpenGooglePhotos = { navigator.push(Route.GooglePhotos) }.takeIf { BuildConfig.GOOGLE_OAUTH_CLIENT_ID.isNotEmpty() },
        )
        Route.Onboarding -> OnboardingPlaceholder(back)
        Route.GooglePhotos -> GooglePhotosPlaceholder(back)
    }
}

/** The screens that read the library wait behind the access gate (PRD §1.4). */
@Composable
private fun Gated(access: AccessGateState?, emptyLibraryPages: Boolean = false, content: @Composable () -> Unit) {
    if (access == null) content() else AccessGated(access, emptyLibraryPages, content)
}
