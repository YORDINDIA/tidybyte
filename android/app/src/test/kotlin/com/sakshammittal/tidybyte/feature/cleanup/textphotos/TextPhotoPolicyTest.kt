package com.sakshammittal.tidybyte.feature.cleanup.textphotos

import com.sakshammittal.tidybyte.core.analysis.api.TextAmount
import com.sakshammittal.tidybyte.core.analysis.ml.OcrLine
import com.sakshammittal.tidybyte.core.analysis.ml.textAmount
import com.sakshammittal.tidybyte.fakes.FakeScanRun
import com.sakshammittal.tidybyte.fakes.mediaItem
import com.sakshammittal.tidybyte.feature.cleanup.common.ItemSort
import com.sakshammittal.tidybyte.feature.cleanup.common.SavedItem
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** AND-30: the text-heavy edges, the confidence floor, candidates, each age, the visible list and sorts, and the scan. */
class TextPhotoPolicyTest {
    private val zone = ZoneId.of("Europe/Berlin")

    private companion object {
        const val DAY0 = 1_000L
        const val DAY1 = DAY0 + 86_400_000L
        const val DAY40 = DAY0 + 40 * 86_400_000L
    }

    private fun ms(year: Int, month: Int, day: Int, hour: Int = 10) = ZonedDateTime.of(year, month, day, hour, 0, 0, 0, zone).toInstant().toEpochMilli()

    private fun amount(characters: Int, lines: Int, succeeded: Boolean = true) = TextAmount(characters, lines, 0.1f, succeeded)

    @Test
    fun textHeavyIs80CharactersOr4LinesWith40() {
        assertFalse(amount(79, 3).isTextHeavy)
        assertTrue(amount(80, 1).isTextHeavy)
        assertTrue(amount(40, 4).isTextHeavy)
        assertFalse(amount(39, 4).isTextHeavy)
        assertFalse(amount(79, 3).isTextHeavy)
        assertFalse("A failed read is not text", amount(500, 20, succeeded = false).isTextHeavy)
    }

    @Test
    fun onlyElementsAtConfidence05OrAboveCount() {
        val text = "a".repeat(80)
        assertFalse(textAmount(listOf(OcrLine(null, listOf(text to 0.49f))), 100, 100).isTextHeavy)
        assertTrue(textAmount(listOf(OcrLine(null, listOf(text to 0.5f))), 100, 100).isTextHeavy)
        // ML Kit gives no confidence on some elements: they count.
        assertTrue(textAmount(listOf(OcrLine(null, listOf(text to Float.NaN))), 100, 100).isTextHeavy)
        // Punctuation is not alphanumeric.
        assertFalse(textAmount(listOf(OcrLine(null, listOf("-".repeat(80) + "a" to 0.9f))), 100, 100).isTextHeavy)
    }

    @Test
    fun eachAgeIsCalendarArithmeticInTheZone() {
        val now = ms(2026, 3, 31)
        assertEquals(ms(2026, 3, 17), TextPhotoAge.TwoWeeks.cutoffMs(now, zone))
        // 31 March minus a month is the last day of February.
        assertEquals(ms(2026, 2, 28), TextPhotoAge.OneMonth.cutoffMs(now, zone))
        assertEquals(ms(2025, 12, 31), TextPhotoAge.ThreeMonths.cutoffMs(now, zone))
        assertEquals(ms(2025, 3, 31), TextPhotoAge.OneYear.cutoffMs(now, zone))
        assertEquals(
            listOf("textPhotos.twoWeeks", "textPhotos.oneMonth", "textPhotos.threeMonths", "textPhotos.oneYear"),
            TextPhotoAge.entries.map { it.deckKey },
        )
    }

    @Test
    fun candidatesAreOldEnoughPhotosNotScreenshotsNotFavorites() {
        val now = ms(2026, 3, 31)
        val query = TextPhotoPolicy.candidates(now, zone)
        val old = ms(2026, 3, 17)
        assertTrue("Exactly 2 weeks old", query.matches(mediaItem(1, dateTakenMs = old)))
        assertFalse("13 days old", query.matches(mediaItem(2, dateTakenMs = ms(2026, 3, 18))))
        assertFalse(query.matches(mediaItem(3, dateTakenMs = old, displayName = "Screenshot_20260301.png")))
        assertFalse(query.matches(mediaItem(4, dateTakenMs = old, relativePath = "Pictures/Screenshots/")))
        assertFalse(query.matches(mediaItem(5, dateTakenMs = old, isFavorite = true)))
        assertFalse(query.matches(mediaItem(6, dateTakenMs = old, mimeType = "video/mp4")))
        // No DATE_TAKEN: DATE_MODIFIED is the date (PRD §1.2).
        assertTrue(query.matches(mediaItem(7, dateTakenMs = null, dateModifiedMs = old)))
    }

    @Test
    fun theAgeFilterUsesTheScanTimeAndEachSortWorks() {
        val scannedAt = ms(2026, 3, 31)
        val weeks3 = mediaItem(1, dateTakenMs = ms(2026, 3, 10), sizeBytes = 3_000)
        val months2 = mediaItem(2, dateTakenMs = ms(2026, 1, 31), sizeBytes = 1_000)
        val months6 = mediaItem(3, dateTakenMs = ms(2025, 9, 30), sizeBytes = 2_000)
        val years2 = mediaItem(4, dateTakenMs = ms(2024, 3, 31), sizeBytes = 500)
        val photos = listOf(months2, years2, weeks3, months6)
        fun keys(age: TextPhotoAge, sort: ItemSort = ItemSort.Oldest) =
            TextPhotoPolicy.visible(photos, age, scannedAt, sort, zone).map { it.id }
        assertEquals(listOf(4L, 3, 2, 1), keys(TextPhotoAge.TwoWeeks))
        assertEquals(listOf(4L, 3, 2), keys(TextPhotoAge.OneMonth))
        assertEquals(listOf(4L, 3), keys(TextPhotoAge.ThreeMonths))
        assertEquals(listOf(4L), keys(TextPhotoAge.OneYear))
        assertEquals(listOf(1L, 2, 3, 4), keys(TextPhotoAge.TwoWeeks, ItemSort.Newest))
        assertEquals(listOf(1L, 3, 2, 4), keys(TextPhotoAge.TwoWeeks, ItemSort.Largest))
        assertEquals(listOf(ItemSort.Oldest, ItemSort.Newest, ItemSort.Largest), TextPhotoPolicy.sorts)
        assertEquals(TextPhotoAge.OneMonth, TextPhotoPolicy.defaultAge)
    }

    @Test
    fun aSavedPhotoLeavesWhenEditedNewlyFavoriteNewlyAScreenshotOrGoneUnderFullAccess() {
        val saved = mediaItem(1)
        assertFalse(TextPhotoPolicy.isStale(saved, saved, fullAccess = true))
        assertTrue("Edited", TextPhotoPolicy.isStale(saved, saved.copy(sizeBytes = 900_000), fullAccess = false))
        assertFalse("A trash and a Restore change only the generation", TextPhotoPolicy.isStale(saved, saved.copy(generationModified = 99), fullAccess = true))
        assertTrue("Favorite", TextPhotoPolicy.isStale(saved, saved.copy(isFavorite = true), fullAccess = false))
        assertTrue("Screenshot", TextPhotoPolicy.isStale(saved, saved.copy(relativePath = "Pictures/Screenshots/"), fullAccess = false))
        assertTrue("Gone", TextPhotoPolicy.isStale(saved, null, fullAccess = true))
        assertFalse("Not in the selection is not gone (SAFE-17)", TextPhotoPolicy.isStale(saved, null, fullAccess = false))
    }

    @Test
    fun theScanSortsSkipsFailsCheckpointsAndResumes() = runBlocking {
        // 25 candidates: every 5th is text, id 7 has no image, id 9 fails to read.
        val items = (25L downTo 1).map { mediaItem(it) }
        val reads = mutableListOf<Long>()
        val scanner = TextPhotoScanner { item ->
            reads += item.id
            when {
                item.id == 7L -> null
                item.id == 9L -> amount(0, 0, succeeded = false)
                item.id % 5 == 0L -> amount(120, 6)
                else -> amount(10, 1)
            }
        }
        val first = FakeScanRun<TextPhotoCheckpoint>(stopAfter = 1)
        try {
            scanner.scan(first, DAY0, items)
            error("The run should stop at its first checkpoint")
        } catch (_: CancellationException) {
        }
        val checkpoint = first.checkpoints.single()
        assertEquals(10, checkpoint.next)
        // Key order, not the query order: external_primary:1, :10, :11 ... sort as strings.
        val byKey = items.sortedBy { it.key }.map { it.id }
        assertEquals(byKey.take(10), reads)

        reads.clear()
        val resumed = FakeScanRun(resumeFrom = checkpoint)
        val result = scanner.scan(resumed, DAY1, items.shuffled())
        assertEquals("The resume reads only the rest", byKey.drop(10), reads)
        assertEquals("A resume keeps the first scan time", DAY0, result.scannedAtMs)
        assertEquals(listOf(5L, 10, 15, 20, 25), result.photos.map(SavedItem::id).sorted())
        assertEquals(1, result.skipped)
        assertEquals(1, result.failed)
        assertEquals(1f, resumed.progress.last())

        // A photo aged in, or one was deleted or edited: other candidates, so the scan starts again at the new time.
        for (changed in listOf(items + mediaItem(26), items.drop(1), items.drop(1) + items[0].copy(generationModified = 99))) {
            reads.clear()
            val restart = scanner.scan(FakeScanRun(resumeFrom = checkpoint), DAY40, changed)
            assertEquals(changed.size, reads.size)
            assertEquals(DAY40, restart.scannedAtMs)
        }
    }
}
