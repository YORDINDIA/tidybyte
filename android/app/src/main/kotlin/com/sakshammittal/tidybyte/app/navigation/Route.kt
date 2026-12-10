package com.sakshammittal.tidybyte.app.navigation

import androidx.navigation3.runtime.NavKey
import com.sakshammittal.tidybyte.core.media.api.CleanupTool
import com.sakshammittal.tidybyte.core.media.api.SwipeFilter
import kotlinx.serialization.Serializable

/** Every screen. Routes are saved in the back stack, so they hold only small values: key lists go through `IdHandoff`. */
@Serializable
sealed interface Route : NavKey {
    @Serializable data object Swipe : Route

    @Serializable data object Cleanup : Route

    @Serializable data object Storage : Route

    @Serializable data object Settings : Route

    /** [deckKey] null = an unsaved session. A tool passes its own key (PRD §2.1); else use `filter.deckKey`. */
    @Serializable data class SwipeSession(val filter: SwipeFilter, val deckKey: String?) : Route

    @Serializable data class Tool(val tool: CleanupTool) : Route

    /** Pushed on the Storage tab. */
    @Serializable data object Activity : Route

    /** Reached from Storage and Settings (AND-50). */
    @Serializable data object RecentlyDeleted : Route

    @Serializable data object CompressionHistory : Route

    /** `google` flavor only. */
    @Serializable data object GooglePhotos : Route

    /** Settings > About > Open-source licenses. */
    @Serializable data object Licenses : Route

    /** First run, and Settings > Swipe Guide. */
    @Serializable data object Onboarding : Route
}

/** The four tabs, each with its own back stack. */
enum class Tab(val root: Route) {
    Swipe(Route.Swipe),
    Cleanup(Route.Cleanup),
    Storage(Route.Storage),
    Settings(Route.Settings),
}
