package com.sakshammittal.tidybyte.core.media.api

import com.sakshammittal.tidybyte.fakes.mediaItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DetectionRulesTest {
    private fun video(id: Long, name: String, path: String = "Movies/") =
        mediaItem(id, displayName = name, relativePath = path, mimeType = "video/mp4")

    @Test
    fun screenshotByFolderOrName() {
        assertTrue(MediaQueries.isScreenshot(mediaItem(1, relativePath = "DCIM/Screenshots/")))
        assertTrue(MediaQueries.isScreenshot(mediaItem(2, relativePath = "Pictures/screenshots/")))
        assertTrue(MediaQueries.isScreenshot(mediaItem(3, displayName = "Screenshot_20240305-101010.png")))
        assertFalse(MediaQueries.isScreenshot(mediaItem(4)))
        assertFalse(MediaQueries.isScreenshot(video(5, "clip.mp4", "DCIM/Screenshots/")))
    }

    @Test
    fun screenRecordingByNameOrPath() {
        assertTrue(MediaQueries.isScreenRecording(video(1, "RPReplay_Final1700000000.MP4")))
        assertTrue(MediaQueries.isScreenRecording(video(2, "Screen_Recording_20240305.mp4")))
        assertTrue(MediaQueries.isScreenRecording(video(3, "clip.mp4", "Movies/Screenrecorder/")))
        assertTrue(MediaQueries.isScreenRecording(video(4, "screen-record-1.mp4")))
        assertFalse(MediaQueries.isScreenRecording(video(5, "VID_20240305.mp4")))
        assertFalse(MediaQueries.isScreenRecording(mediaItem(6, displayName = "Screen_Recording.jpg")))
    }

    @Test
    fun unfiledIsTheDefaultFolderSetIgnoringCase() {
        listOf("DCIM/", "DCIM/Camera/", "DCIM/Screenshots/", "Pictures/", "Pictures/Screenshots/", "Movies/", "Download/")
            .forEach { assertTrue(it, MediaQueries.isUnfiled(mediaItem(1, relativePath = it))) }
        assertTrue(MediaQueries.isUnfiled(mediaItem(1, relativePath = "dcim/camera/")))
        assertFalse(MediaQueries.isUnfiled(mediaItem(1, relativePath = "Pictures/Trips/")))
        assertFalse(MediaQueries.isUnfiled(mediaItem(1, relativePath = "DCIM/Camera/Sub/")))
        assertEquals(7, MediaQueries.defaultFolders.size)
    }

    @Test
    fun toolQueries() {
        val unknownSize = mediaItem(1, sizeBytes = 0)
        val big = mediaItem(2, sizeBytes = 50_000_000)
        assertFalse(MediaQueries.largeFiles(10_000_000).matches(unknownSize))
        assertTrue(MediaQueries.largeFiles(10_000_000).matches(big))

        val chat = MediaQueries.chatMedia(setOf("Pictures/WhatsApp/"))
        assertTrue(chat.matches(mediaItem(3, relativePath = "Pictures/WhatsApp/Sent/")))
        assertFalse(chat.matches(mediaItem(4, relativePath = "Pictures/")))

        val text = MediaQueries.textPhotoCandidates(cutoffMs = 10_000)
        assertTrue(text.matches(mediaItem(5)))
        assertFalse(text.matches(mediaItem(6, isFavorite = true)))
        assertFalse(text.matches(mediaItem(7, displayName = "Screenshot_1.png")))
        assertFalse(text.matches(mediaItem(11)))
        assertFalse(MediaQueries.screenshots.matches(mediaItem(8)))
        assertTrue(MediaQueries.screenRecordings.matches(video(9, "screenrecord.mp4")))
    }

    @Test
    fun sortsPutUnknownSizesLastAndUseDateTakenThenModified() {
        val items = listOf(mediaItem(1, sizeBytes = 0), mediaItem(2, sizeBytes = 5), mediaItem(3, sizeBytes = 9))
        assertEquals(listOf(3L, 2L, 1L), items.sortedWith(MediaSort.LargestFirst.comparator).map { it.id })

        val noDate = mediaItem(4, dateTakenMs = null, dateModifiedMs = 99_000)
        assertEquals(99_000, noDate.dateMs)
        assertEquals("external_primary:4", noDate.key)
    }
}
