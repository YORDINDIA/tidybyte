package com.sakshammittal.tidybyte.core.work.snapshot

import com.sakshammittal.tidybyte.core.work.snapshot.ReclaimKind.LargeFiles
import com.sakshammittal.tidybyte.core.work.snapshot.ReclaimKind.LargeVideos
import com.sakshammittal.tidybyte.core.work.snapshot.ReclaimKind.MotionPhotos
import com.sakshammittal.tidybyte.core.work.snapshot.ReclaimKind.SavedFromApps
import com.sakshammittal.tidybyte.core.work.snapshot.ReclaimKind.Screenshots
import com.sakshammittal.tidybyte.fakes.mediaItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** iOS `ReclaimBucketer` (`Models/MediaLibraryStats.swift:89-151`) and the PRD §4.1 order. */
class ReclaimBucketerTest {
    private val threshold = 10_000_000L

    @Test
    fun eachItemCountsOnlyInTheFirstBucketItMatches() {
        val items = listOf(
            // Large too, but a screenshot first.
            mediaItem(1, displayName = "Screenshot_1.png", relativePath = "Pictures/Screenshots/", sizeBytes = 50_000_000),
            mediaItem(2, displayName = "PXL_2.MP.jpg", sizeBytes = 40_000_000),
            mediaItem(3, displayName = "VID-20240101-WA0001.mp4", relativePath = "Movies/", mimeType = "video/mp4", sizeBytes = 200_000_000),
            mediaItem(4, displayName = "FB_IMG_4.jpg", relativePath = "Pictures/", sizeBytes = 30_000_000),
            mediaItem(5, sizeBytes = 20_000_000),
            mediaItem(6, sizeBytes = 1_000_000),
        )

        val buckets = ReclaimBucketer.buckets(items, threshold)

        assertEquals(listOf(Screenshots, MotionPhotos, LargeVideos, SavedFromApps, LargeFiles), buckets.map { it.kind })
        assertEquals(
            listOf(listOf("external_primary:1"), listOf("external_primary:2"), listOf("external_primary:3"),
                listOf("external_primary:4"), listOf("external_primary:5")),
            buckets.map { it.keys },
        )
        assertEquals(listOf(50_000_000L, 20_000_000L, 100_000_000L, 30_000_000L, 20_000_000L), buckets.map { it.bytes })
    }

    @Test
    fun theHalvedBucketsHalveTheirSum() {
        val buckets = ReclaimBucketer.buckets(
            listOf(
                mediaItem(1, displayName = "MVIMG_1.jpg", sizeBytes = 3),
                mediaItem(2, displayName = "MVIMG_2.jpg", sizeBytes = 3),
                mediaItem(3, displayName = "VID_3.mp4", mimeType = "video/mp4", sizeBytes = 100_000_001),
                mediaItem(4, displayName = "VID_4.mp4", mimeType = "video/mp4", sizeBytes = 100_000_002),
            ),
            threshold,
        )
        // Per item, 3 / 2 + 3 / 2 would be 2.
        assertEquals(ReclaimBucket(MotionPhotos, 2, 3, listOf("external_primary:1", "external_primary:2")), buckets[0])
        assertEquals(100_000_001L, buckets[1].bytes)
    }

    @Test
    fun aLargeVideoIsStrictlyAbove100MbAndALargeFileIsAtTheThreshold() {
        fun kinds(vararg sizes: Pair<String, Long>) = ReclaimBucketer.buckets(
            sizes.mapIndexed { i, (mime, size) -> mediaItem(i + 1L, displayName = "VID_$i", mimeType = mime, sizeBytes = size) },
            threshold,
        ).map { it.kind to it.count }

        assertEquals(listOf(LargeFiles to 1), kinds("video/mp4" to 100_000_000))
        assertEquals(listOf(LargeVideos to 1), kinds("video/mp4" to 100_000_001))
        assertEquals(listOf(LargeFiles to 1), kinds("video/mp4" to threshold))
        assertEquals(emptyList<Pair<ReclaimKind, Int>>(), kinds("video/mp4" to threshold - 1))
    }

    @Test
    fun originFollowsTheIosRuleWithTheAndroidPaths() {
        fun saved(name: String, path: String = "Pictures/", mime: String = "image/jpeg") =
            OriginRules.isSavedFromApp(mediaItem(1, displayName = name, relativePath = path, mimeType = mime))

        assertFalse(saved("IMG_1.jpg"))
        assertFalse(saved("photo.jpg", path = "DCIM/Camera/"))
        assertFalse(saved("RAW_1.dng"))
        assertFalse(saved("Screenshot_1.png"))
        assertTrue("an image with no camera sign", saved("photo.jpg"))
        assertTrue(saved("IMG-20240101-WA0001.mp4", mime = "video/mp4"))
        assertTrue(saved("clip.mp4", path = "Android/media/org.telegram.messenger/Telegram/", mime = "video/mp4"))
        assertFalse("a bare -WA is not WhatsApp", saved("Trip-WALL.mp4", mime = "video/mp4"))
        assertFalse("a video with no marker is unknown", saved("clip.mp4", mime = "video/mp4"))
    }

    @Test
    fun motionPhotosAreJpegOrHeicByName() {
        fun motion(name: String, mime: String = "image/jpeg") =
            OriginRules.isMotionPhoto(mediaItem(1, displayName = name, mimeType = mime))

        assertTrue(motion("PXL_20240101_120000000.MP.jpg"))
        assertTrue(motion("MVIMG_20190101_120000.jpg"))
        assertTrue(motion("PXL_1.MP.heic", mime = "image/heic"))
        assertFalse(motion("PXL_1.MP.png", mime = "image/png"))
        assertFalse(motion("PXL_1.jpg"))
    }
}
