package com.sakshammittal.tidybyte.feature.cleanup.common

import com.sakshammittal.tidybyte.fakes.mediaItem
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Test

/** iOS `MediaAssetFilter.swift` orders. */
class SortsTest {
    private val small = mediaItem(1, displayName = "b.jpg", sizeBytes = 10, dateTakenMs = 3)
    private val unknown = mediaItem(2, displayName = "A.jpg", sizeBytes = 0, dateTakenMs = 1)
    private val video = mediaItem(3, displayName = "c.mp4", mimeType = "video/mp4", sizeBytes = 50, dateTakenMs = 2)

    /** SAFE-19: an unknown size sorts last under Largest. */
    @Test
    fun safe19_largestPutsUnknownSizeLast() {
        assertEquals(listOf(video, small, unknown), ItemSort.Largest.sort(listOf(unknown, small, video)))
    }

    @Test
    fun itemOrders() {
        val all = listOf(small, unknown, video)
        assertEquals(listOf(small, video, unknown), ItemSort.Newest.sort(all))
        assertEquals(listOf(unknown, video, small), ItemSort.Oldest.sort(all))
        assertEquals(listOf(unknown, small, video), ItemSort.Filename.sort(all, Locale.US))
        assertEquals(listOf(video, small, unknown), ItemSort.Longest.sort(all))
        assertEquals(ItemSort.entries - ItemSort.Longest, ItemSort.options(includingVideos = false))
    }

    @Test
    fun mediaFilter() {
        val all = listOf(small, video)
        assertEquals(listOf(small), MediaFilter.Photos.apply(all))
        assertEquals(listOf(video), MediaFilter.Videos.apply(all))
        assertEquals(all, MediaFilter.All.apply(all))
    }

    @Test
    fun groupOrders() {
        val two = MediaGroup("two", listOf(small, unknown), small.key)
        val one = MediaGroup("one", listOf(video), video.key)
        assertEquals(listOf(two, one), GroupSort.MostItems.sort(listOf(one, two)))
        assertEquals(listOf(one, two), GroupSort.Largest.sort(listOf(two, one)))
        assertEquals(listOf(two, one), GroupSort.Newest.sort(listOf(one, two)))
        assertEquals(listOf(two, one), GroupSort.Oldest.sort(listOf(one, two)))
    }
}
