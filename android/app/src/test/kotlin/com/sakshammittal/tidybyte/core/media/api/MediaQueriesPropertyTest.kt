package com.sakshammittal.tidybyte.core.media.api

import com.sakshammittal.tidybyte.fakes.forAll
import com.sakshammittal.tidybyte.fakes.mediaItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Detection rules as properties: 82a2aae (chat folder paths), 989377a (Pixel recordings), screenshots never video. */
class MediaQueriesPropertyTest {
    private val segments = listOf("Download", "Pictures", "WhatsApp", "Telegram", "Sub", "Downloads", "DCIM", "Signal", "x")

    @Test
    fun aPathEntryMatchesExactlyThatFolderAndItsSubfolders() = forAll { random, _ ->
        val path = List(random.nextInt(1, 4)) { segments.random(random) }.joinToString("/", postfix = "/")
        val entryFolder = List(random.nextInt(1, 3)) { segments.random(random) }.joinToString("/")
        val entry = if (random.nextBoolean()) "$entryFolder/" else "/$entryFolder/"
        val expected = path.lowercase().startsWith("${entryFolder.lowercase()}/")
        val matched = MediaQueries.chatBucket(path, path.trimEnd('/').substringAfterLast('/'), listOf(entry)) != null
        assertEquals("path $path entry $entry", expected, matched)
    }

    @Test
    fun aBucketEntryMatchesAWholeFolderNameOnly() = forAll { random, _ ->
        val path = List(random.nextInt(1, 4)) { segments.random(random) }.joinToString("/", postfix = "/")
        val bucket = path.trimEnd('/').substringAfterLast('/')
        val entry = segments.random(random)
        val expected = path.split('/').any { it.equals(entry, ignoreCase = true) }
        assertEquals("path $path entry $entry", expected, MediaQueries.chatBucket(path, bucket, listOf(entry)) != null)
    }

    @Test
    fun pixelRecordingNamesAreDetectedAndNearMissesAreNot() = forAll { random, _ ->
        val date = "%08d".format(random.nextInt(0, 100_000_000))
        val time = "%06d".format(random.nextInt(0, 1_000_000))
        val ext = if (random.nextBoolean()) "mp4" else "MP4"
        val prefix = if (random.nextBoolean()) "screen" else "Screen"
        val good = "$prefix-$date-$time.$ext"
        fun video(name: String) = mediaItem(1, displayName = name, mimeType = "video/mp4", relativePath = "DCIM/Camera/")
        assertTrue(good, MediaQueries.isScreenRecording(video(good)))
        val nearMiss = listOf("$prefix-${date.drop(1)}-$time.$ext", "$prefix-$date-${time}0.$ext", "$prefix$date-$time.$ext", "$prefix-$date-$time.mkv")
            .random(random)
        assertFalse(nearMiss, MediaQueries.isScreenRecording(video(nearMiss)))
        // A photo is never a screen recording, whatever its name.
        assertFalse(MediaQueries.isScreenRecording(mediaItem(1, displayName = good, mimeType = "image/jpeg")))
    }

    @Test
    fun aVideoIsNeverAScreenshot() = forAll { random, _ ->
        val path = listOf("Pictures/Screenshots/", "DCIM/Screenshots/", "DCIM/Camera/").random(random)
        val name = listOf("Screenshot_1.png", "screenshot_2.mp4", "IMG_3.jpg").random(random)
        val mime = listOf("video/mp4", "image/png").random(random)
        val item = mediaItem(1, displayName = name, relativePath = path, mimeType = mime)
        if (item.isVideo) assertFalse(MediaQueries.isScreenshot(item))
        else assertEquals(path.contains("Screenshots/") || name.startsWith("Screenshot_", ignoreCase = true), MediaQueries.isScreenshot(item))
    }
}
