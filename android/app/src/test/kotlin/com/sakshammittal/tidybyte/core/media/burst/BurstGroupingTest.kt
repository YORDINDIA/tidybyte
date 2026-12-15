package com.sakshammittal.tidybyte.core.media.burst

import com.sakshammittal.tidybyte.fakes.mediaItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BurstGroupingTest {
    private fun spaced(id: Long, name: String, seconds: Long = id * 10) = mediaItem(id, displayName = name, dateTakenMs = seconds * 1000)

    @Test
    fun namedGroupsMatchTheFullScanWithoutGroupingUnrelatedTimeRuns() {
        val frames = listOf(
            spaced(5, "20231015_143022_002.jpg"),
            spaced(2, "IMG_burst20231015141241_COVER.jpg"),
            spaced(4, "20231015_143022_001.jpg"),
            spaced(1, "IMG_burst20231015141241.jpg"),
        )
        val library = (6L..100L).map { mediaItem(it) } + frames
        val named = BurstGrouping.namedGroups(library)
        assertEquals(listOf(listOf(1L, 2L), listOf(4L, 5L)), named.map { it.frames.map { photo -> photo.id } })
        assertEquals(listOf(2L, 4L), named.map { it.keeper.id })
        assertEquals(named, BurstGrouping.groups(library) { false })
    }

    @Test
    fun pixelFramesShareTheDigitsAndTheCoverIsTheKeeper() {
        val frames = listOf(
            spaced(1, "00000IMG_00000_BURST20231015143022123.jpg"),
            spaced(2, "00001IMG_00001_BURST20231015143022123_COVER.jpg"),
            spaced(3, "00002IMG_00002_BURST20231015143022123.jpg"),
        )
        val burst = BurstGrouping.groups(frames) { false }.single()
        assertEquals(frames, burst.frames)
        assertEquals(frames[1], burst.keeper)
    }

    @Test
    fun samsungFramesShareTheBaseAndTheFirstFrameIsTheKeeper() {
        val frames = listOf(spaced(1, "20231015_143022_001.jpg"), spaced(2, "20231015_143022_002.jpg"))
        val burst = BurstGrouping.groups(frames) { false }.single()
        assertNull(burst.cover)
        assertEquals(frames[0], burst.keeper)
    }

    @Test
    fun aSingleOemFrameTrailingDigitsAndVideosAreNotBursts() {
        val items = listOf(
            spaced(1, "00000IMG_00000_BURST20231015143022123.jpg"),
            spaced(2, "IMG_0001.jpg"),
            spaced(3, "IMG_0002.jpg"),
            spaced(4, "20231015_143022_001.mp4").copy(mimeType = "video/mp4"),
            spaced(5, "20231015_143022_002.mp4").copy(mimeType = "video/mp4"),
        )
        assertTrue(BurstGrouping.groups(items) { true }.isEmpty())
    }

    @Test
    fun aTimeRunIsABurstOnlyWhenConfirmed() {
        val run = (1L..3L).map { mediaItem(it) } // 1 s apart, same size, same folder
        assertEquals(run, BurstGrouping.groups(run) { true }.single().frames)
        assertTrue(BurstGrouping.groups(run) { false }.isEmpty())
    }

    @Test
    fun aTimeRunBreaksOnGapSizeOrFolderAndNeedsThreeFrames() {
        assertTrue(BurstGrouping.timeRuns((1L..2L).map { mediaItem(it) }).isEmpty())
        val gap = listOf(mediaItem(1), mediaItem(2), mediaItem(3, dateTakenMs = 3_001 + 1_000))
        assertTrue(BurstGrouping.timeRuns(gap).isEmpty())
        val resized = listOf(mediaItem(1), mediaItem(2), mediaItem(3).copy(width = 1000))
        assertTrue(BurstGrouping.timeRuns(resized).isEmpty())
        val moved = listOf(mediaItem(1), mediaItem(2), mediaItem(3, relativePath = "Pictures/"))
        assertTrue(BurstGrouping.timeRuns(moved).isEmpty())
    }

    @Test
    fun oemFramesNeverJoinATimeRun() {
        val items = listOf(
            mediaItem(1, displayName = "20231015_143022_001.jpg"),
            mediaItem(2, displayName = "20231015_143022_002.jpg"),
            mediaItem(3),
            mediaItem(4),
        )
        val bursts = BurstGrouping.groups(items) { true }
        assertEquals(1, bursts.size)
        assertEquals(listOf(1L, 2L), bursts.single().frames.map { it.id })
    }
}
