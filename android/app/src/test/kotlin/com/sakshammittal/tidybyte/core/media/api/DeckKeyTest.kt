package com.sakshammittal.tidybyte.core.media.api

import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DeckKeyTest {
    @Test
    fun everyFilterHasTheIosDeckKey() {
        // iOS SwipeSessionRoute.swift:22-35.
        val expected = listOf(
            SwipeFilter.AllMedia to "allMedia",
            SwipeFilter.AllMediaBefore(LocalDate.of(2024, 3, 5).toEpochDay()) to "allMediaBefore.2024-03-05",
            SwipeFilter.NotInAnyAlbum to "notInAnyAlbum",
            SwipeFilter.Album("Pictures/Trips/") to "album.Pictures/Trips/",
            SwipeFilter.NotSwipedYet to "notSwipedYet",
            SwipeFilter.Screenshots to "screenshots",
            SwipeFilter.WorstShots to "worstShots",
            SwipeFilter.LargestFirst to "largestFirst",
            SwipeFilter.Custom("handoff") to null,
        )
        expected.forEach { (filter, key) -> assertEquals(filter.toString(), key, filter.deckKey) }
        // Fails when a filter is added without a row above.
        expected.forEach { (filter, _) ->
            when (filter) {
                SwipeFilter.AllMedia, is SwipeFilter.AllMediaBefore, SwipeFilter.NotInAnyAlbum, is SwipeFilter.Album,
                SwipeFilter.NotSwipedYet, SwipeFilter.Screenshots, SwipeFilter.WorstShots, SwipeFilter.LargestFirst,
                is SwipeFilter.Custom -> Unit
            }
        }
    }

    @Test
    fun dayKeyIsZeroPaddedIso() {
        assertEquals("allMediaBefore.0999-01-09", SwipeFilter.AllMediaBefore(LocalDate.of(999, 1, 9).toEpochDay()).deckKey)
    }

    @Test
    fun allMediaBeforeIncludesTheWholeLocalDay() {
        val zone = ZoneId.of("Asia/Kolkata")
        val query = SwipeFilter.AllMediaBefore(LocalDate.of(2024, 3, 5).toEpochDay()).toQuery(zone)!!
        val lastMs = ZonedDateTime.of(2024, 3, 5, 23, 59, 59, 999_000_000, zone).toInstant().toEpochMilli()
        assertEquals(lastMs, query.takenAtOrBeforeMs)
    }

    @Test
    fun queriesFollowTheFilter() {
        assertEquals(MediaQueries.all, SwipeFilter.NotSwipedYet.toQuery())
        assertEquals(MediaQueries.unfiled, SwipeFilter.NotInAnyAlbum.toQuery())
        assertEquals(MediaQueries.screenshots, SwipeFilter.Screenshots.toQuery())
        assertEquals(MediaSort.LargestFirst, SwipeFilter.LargestFirst.toQuery()?.sort)
        assertEquals(setOf("Pictures/Trips/"), SwipeFilter.Album("Pictures/Trips/").toQuery()?.folders)
        assertNull(SwipeFilter.Custom("handoff").toQuery())
    }
}
