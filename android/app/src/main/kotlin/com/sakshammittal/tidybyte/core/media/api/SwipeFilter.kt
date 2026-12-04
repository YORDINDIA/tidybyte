package com.sakshammittal.tidybyte.core.media.api

import java.time.LocalDate
import java.time.ZoneId
import kotlinx.serialization.Serializable

/** What a swipe deck shows. Long key lists never go in a route: [Custom] carries an `IdHandoff` key. */
@Serializable
sealed interface SwipeFilter {
    @Serializable data object AllMedia : SwipeFilter

    /** Media dated on or before the end of local day [epochDay]. */
    @Serializable data class AllMediaBefore(val epochDay: Long) : SwipeFilter

    @Serializable data object NotInAnyAlbum : SwipeFilter

    /** One folder, by `RELATIVE_PATH`, for example `Pictures/Trips/`. */
    @Serializable data class Album(val relativePath: String) : SwipeFilter

    @Serializable data object NotSwipedYet : SwipeFilter

    @Serializable data object Screenshots : SwipeFilter

    @Serializable data object WorstShots : SwipeFilter

    @Serializable data object LargestFirst : SwipeFilter

    /** An explicit key list held in `IdHandoff` under [handoffKey]. Not saved: its deck key is null. */
    @Serializable data class Custom(val handoffKey: String) : SwipeFilter
}

/** The saved-deck key, with the iOS strings (`SwipeSessionRoute.swift:22-35`). Null = the deck is not saved. */
val SwipeFilter.deckKey: String?
    get() = when (this) {
        SwipeFilter.AllMedia -> "allMedia"
        // LocalDate.toString is ISO yyyy-MM-dd with ASCII digits in every locale.
        is SwipeFilter.AllMediaBefore -> "allMediaBefore.${LocalDate.ofEpochDay(epochDay)}"
        SwipeFilter.NotInAnyAlbum -> "notInAnyAlbum"
        is SwipeFilter.Album -> "album.$relativePath"
        SwipeFilter.NotSwipedYet -> "notSwipedYet"
        SwipeFilter.Screenshots -> "screenshots"
        SwipeFilter.WorstShots -> "worstShots"
        SwipeFilter.LargestFirst -> "largestFirst"
        is SwipeFilter.Custom -> null
    }

/**
 * The library query behind a filter; null for [SwipeFilter.Custom]. The caller removes swiped keys for
 * `NotSwipedYet` and `LargestFirst`, and scores `WorstShots`.
 */
fun SwipeFilter.toQuery(zone: ZoneId = ZoneId.systemDefault()): MediaQuery? = when (this) {
    SwipeFilter.AllMedia, SwipeFilter.NotSwipedYet -> MediaQueries.all
    is SwipeFilter.AllMediaBefore -> MediaQuery(
        takenAtOrBeforeMs = LocalDate.ofEpochDay(epochDay).plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli() - 1,
    )
    SwipeFilter.NotInAnyAlbum -> MediaQueries.unfiled
    is SwipeFilter.Album -> MediaQueries.album(relativePath)
    SwipeFilter.Screenshots -> MediaQueries.screenshots
    SwipeFilter.WorstShots -> MediaQueries.photos
    SwipeFilter.LargestFirst -> MediaQuery(sort = MediaSort.LargestFirst)
    is SwipeFilter.Custom -> null
}
