package com.sakshammittal.tidybyte.app.navigation

import com.sakshammittal.tidybyte.core.media.api.CleanupTool
import com.sakshammittal.tidybyte.core.media.api.SwipeFilter
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Test

class RouteSerializationTest {
    @Test
    fun everyRouteSurvivesAJsonRoundTrip() {
        val routes = listOf(
            Route.Swipe, Route.Cleanup, Route.Storage, Route.Settings,
            Route.SwipeSession(SwipeFilter.AllMediaBefore(19_800), "allMediaBefore.2024-03-18"),
            Route.SwipeSession(SwipeFilter.Album("Pictures/Trips/"), "album.Pictures/Trips/"),
            Route.SwipeSession(SwipeFilter.Custom("handoff-1"), null),
            Route.SwipeSession(SwipeFilter.WorstShots, "worstShots"),
            Route.Tool(CleanupTool.Similar),
            Route.Activity, Route.RecentlyDeleted, Route.CompressionHistory, Route.GooglePhotos, Route.Onboarding,
        )
        routes.forEach {
            val text = Json.encodeToString(Route.serializer(), it)
            assertEquals(text, it, Json.decodeFromString(Route.serializer(), text))
        }
    }

    @Test
    fun everyTabHasItsOwnRoot() {
        assertEquals(Tab.entries.size, Tab.entries.map { it.root }.toSet().size)
    }
}
