package com.sakshammittal.tidybyte.core.work.snapshot

import com.sakshammittal.tidybyte.fakes.mediaItem
import org.junit.Assert.assertEquals
import org.junit.Test

/** iOS `MediaLibraryStats.build` (`Models/MediaLibraryStats.swift:40-80`). */
class LibraryStatsTest {
    private val device = DeviceStorage(totalBytes = 128_000_000_000, freeBytes = 28_000_000_000)
    private val items = listOf(
        mediaItem(1, sizeBytes = 2_000_000),
        mediaItem(2, displayName = "VID_2.mp4", mimeType = "video/mp4", sizeBytes = 150_000_000),
        mediaItem(3, displayName = "Screenshot_3.png", relativePath = "Pictures/Screenshots/", mimeType = "image/png", sizeBytes = 12_000_000),
        mediaItem(4, displayName = "Screenshot_4.png", relativePath = "Pictures/Screenshots/", mimeType = "image/png", sizeBytes = 1_000),
        mediaItem(5, displayName = "PXL_5.MP.jpg", sizeBytes = 4_000_000),
        mediaItem(6, displayName = "FB_IMG_6.jpg", relativePath = "Pictures/", sizeBytes = 11_000_000),
        mediaItem(7, displayName = "unknown.bin", relativePath = "Download/", mimeType = "", sizeBytes = 7),
    )
    private val stats = LibraryStats.build(items, largeFileThresholdBytes = 10_000_000, device = device)

    @Test
    fun theFiveCategoriesSplitTheLibrary() {
        assertEquals(2_000_000L + 11_000_000, stats.photoBytes)
        assertEquals(150_000_000L, stats.videoBytes)
        assertEquals(12_001_000L, stats.screenshotBytes)
        assertEquals(4_000_000L, stats.motionPhotoBytes)
        assertEquals(7L, stats.otherBytes)
        assertEquals(items.sumOf { it.sizeBytes }, stats.mediaBytes)
        assertEquals(2, stats.screenshotCount)
    }

    @Test
    fun largeFilesSkipScreenshotsButKeepWhatAnEarlierWinClaimed() {
        // The video (a large-video win) and the saved image count; the 12 MB screenshot has its own row.
        assertEquals(2, stats.largeFileCount)
        assertEquals(161_000_000L, stats.largeFileBytes)
        assertEquals(null, stats.buckets.firstOrNull { it.kind == ReclaimKind.LargeFiles })
    }

    @Test
    fun savedBytesAndTheReclaimableTotal() {
        // The camera files and the file that is not an image are not saved from an app.
        assertEquals(11_000_000L, stats.savedFromAppBytes)
        assertEquals(12_001_000L + 4_000_000 / 2 + 150_000_000 / 2 + 11_000_000, stats.reclaimableBytes)
        assertEquals(stats.buckets.sumOf { it.bytes }, stats.reclaimableBytes)
        assertEquals(100_000_000_000L, stats.device.usedBytes)
    }
}
