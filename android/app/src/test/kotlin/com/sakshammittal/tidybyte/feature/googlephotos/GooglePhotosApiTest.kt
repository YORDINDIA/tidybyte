package com.sakshammittal.tidybyte.feature.googlephotos

import com.sakshammittal.tidybyte.feature.googlephotos.api.GooglePhotosError
import com.sakshammittal.tidybyte.feature.googlephotos.api.CloudItem
import com.sakshammittal.tidybyte.feature.googlephotos.api.listAllItems
import com.sakshammittal.tidybyte.feature.googlephotos.api.mediaItemsUrl
import com.sakshammittal.tidybyte.feature.googlephotos.api.originalUrl
import com.sakshammittal.tidybyte.feature.googlephotos.api.parseQuota
import com.sakshammittal.tidybyte.feature.googlephotos.api.parseSeconds
import com.sakshammittal.tidybyte.feature.googlephotos.api.parseSession
import com.sakshammittal.tidybyte.feature.googlephotos.api.parsePage
import com.sakshammittal.tidybyte.feature.googlephotos.api.previewUrl
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class GooglePhotosApiTest {
    private val session = """
        {"id":"s-1","pickerUri":"https://photos.google.com/picker/s-1",
         "pollingConfig":{"pollInterval":"3s","timeoutIn":"1800s"},"mediaItemsSet":false}
    """.trimIndent()

    private val page1 = """
        {"mediaItems":[
          {"id":"a","createTime":"2026-01-02T03:04:05.123Z","type":"PHOTO",
           "mediaFile":{"baseUrl":"https://lh3/a","mimeType":"image/jpeg","filename":"IMG_a.jpg",
                        "mediaFileMetadata":{"width":4032,"height":3024}}},
          {"id":"no-base","type":"PHOTO","mediaFile":{"mimeType":"image/jpeg"}}
        ],"nextPageToken":"t+2"}
    """.trimIndent()

    private val page2 = """
        {"mediaItems":[
          {"id":"v","createTime":"2026-01-03T00:00:00Z","type":"VIDEO",
           "mediaFile":{"baseUrl":"https://lh3/v","mimeType":"video/mp4","filename":"clip.mp4"}}
        ]}
    """.trimIndent()

    @Test
    fun sessionReadsThePollingIntervalAndTimeout() {
        val s = parseSession(session)
        assertEquals("s-1", s.id)
        assertEquals(3_000L, s.pollIntervalMs)
        assertEquals(1_800_000L, s.timeoutMs)
        assertFalse(s.mediaItemsSet)
    }

    @Test
    fun sessionDefaultsAndTheOneSecondFloor() {
        val s = parseSession("""{"id":"x","mediaItemsSet":true,"pollingConfig":{"pollInterval":"0.2s"}}""")
        assertEquals(1_000L, s.pollIntervalMs)
        assertEquals(1_800_000L, s.timeoutMs)
        assertEquals("", s.pickerUri)
        assertTrue(s.mediaItemsSet)
    }

    @Test
    fun durationStringsParseOnlyWithATrailingS() {
        assertEquals(12.5, parseSeconds("12.5s")!!, 0.0)
        assertNull(parseSeconds("12.5"))
        assertNull(parseSeconds("abc"))
        assertNull(parseSeconds(null))
    }

    @Test
    fun aPageMapsItemsAndDropsThoseWithoutABaseUrl() {
        val page = parsePage(page1)
        assertEquals(listOf("a"), page.items.map { it.id })
        val photo = page.items.single()
        assertEquals(4032, photo.width)
        assertEquals(3024, photo.height)
        assertEquals("IMG_a.jpg", photo.filename)
        assertEquals(1_767_323_045_123L, photo.createTimeMs)
        assertEquals("t+2", page.nextPageToken)
    }

    @Test
    fun videoTypeAndEmptyTokenAreRead() {
        val page = parsePage(page2)
        assertTrue(page.items.single().isVideo)
        assertNull(page.nextPageToken)
    }

    @Test
    fun listingFollowsEveryPageAndEncodesThePlusInTheToken() {
        val requested = mutableListOf<String?>()
        val items: List<CloudItem> = runBlocking {
            listAllItems { token ->
                requested += token
                if (token == null) page1 else page2
            }
        }
        assertEquals(listOf("a", "v"), items.map { it.id })
        assertEquals(listOf(null, "t+2"), requested)
        assertTrue(mediaItemsUrl("s-1", "t+2").contains("pageToken=t%2B2"))
        assertTrue(mediaItemsUrl("s-1", "t+2").contains("pageSize=100"))
    }

    @Test
    fun aRepeatedPageTokenStopsTheLoop() {
        val repeating = """{"mediaItems":[],"nextPageToken":"same"}"""
        val error = assertThrows(GooglePhotosError.Failed::class.java) {
            runBlocking { listAllItems { repeating } }
        }
        assertEquals("The picker repeated a page token.", error.message)
    }

    @Test
    fun quotaReadsStringNumbersAndAnAbsentLimitIsUnlimited() {
        val quota = parseQuota(
            """{"storageQuota":{"limit":"15000000000","usage":"9000000000","usageInDrive":"3000000000","usageInDriveTrash":"500000000"}}""",
        )
        assertEquals(15_000_000_000L, quota.limit)
        assertEquals(5_500_000_000L, quota.photosAndGmail)
        assertEquals(3_000_000_000L, quota.usageInDrive)

        val unlimited = parseQuota("""{"storageQuota":{"usage":"100","usageInDrive":"200"}}""")
        assertNull(unlimited.limit)
        assertEquals(0L, unlimited.photosAndGmail)
    }

    @Test
    fun urlsForTheItemSizesAndTheOriginal() {
        val photo = CloudItem("a", false, null, "IMG.jpg", "image/jpeg", 1, 1, "https://lh3/a")
        val video = photo.copy(isVideo = true)
        assertEquals("https://lh3/a=w512-h512", previewUrl(photo))
        assertEquals("https://lh3/a=d", originalUrl(photo))
        assertEquals("https://lh3/a=dv", originalUrl(video))
    }
}
