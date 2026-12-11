package com.sakshammittal.tidybyte.feature.cleanup.home

import com.sakshammittal.tidybyte.core.media.api.CleanupTool
import com.sakshammittal.tidybyte.core.media.api.MediaQueries
import com.sakshammittal.tidybyte.core.media.api.ToolCategory
import com.sakshammittal.tidybyte.core.work.snapshot.ReclaimBucketer
import com.sakshammittal.tidybyte.fakes.forAll
import com.sakshammittal.tidybyte.fakes.nextMediaItems
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The Cleanup home's numbers, for any library, threshold, chat folders and saved scan counts. */
class CleanupHomePropertyTest {
    private val chatChoices = listOf("Download/", "WhatsApp Images", "Telegram", "Pictures/Signal/", "Camera")

    /** cb6bd0b: the Chat Media badge counts exactly the items the Chat Media rule matches, for the chosen folders. */
    @Test
    fun theChatBadgeCountsTheItemsTheChatRuleMatches() = forAll { random, _ ->
        val items = random.nextMediaItems()
        val entries = chatChoices.filter { random.nextBoolean() }.ifEmpty { MediaQueries.DEFAULT_CHAT_BUCKETS.toList() }
        val home = CleanupHome.of(items, random.nextLong(1, 2_000_000_000), emptyMap(), entries)
        assertEquals(items.count { MediaQueries.chatBucket(it, entries) != null }, home.counts.getValue(CleanupTool.ChatMedia))
    }

    /** A live library count wins over an older scan count for the query tools; scan tools keep the scan's count. */
    @Test
    fun liveCountsWinOverSavedScanCounts() = forAll { random, _ ->
        val items = random.nextMediaItems()
        val threshold = random.nextLong(1, 2_000_000_000)
        val scanned = CleanupTool.entries.filter { random.nextBoolean() }.associateWith { random.nextInt(0, 500) }
        val home = CleanupHome.of(items, threshold, scanned)
        assertEquals(items.count(MediaQueries.screenshots::matches), home.counts.getValue(CleanupTool.Screenshots))
        assertEquals(items.count(MediaQueries.largeFiles(threshold)::matches), home.counts.getValue(CleanupTool.LargeFiles))
        scanned[CleanupTool.Duplicates]?.let { assertEquals(it, home.counts[CleanupTool.Duplicates]) }
        if (CleanupTool.Duplicates !in scanned) assertEquals(Badge.NotScanned, home.badge(CleanupTool.Duplicates))
    }

    /** The hero total is the Storage tab's and the widget's: one ReclaimBucketer sum, never negative. */
    @Test
    fun theHeroTotalIsTheBucketerSum() = forAll { random, _ ->
        val items = random.nextMediaItems()
        val threshold = random.nextLong(1, 2_000_000_000)
        val buckets = ReclaimBucketer.buckets(items, threshold)
        val home = CleanupHome.of(items, threshold, emptyMap())
        assertEquals(buckets.sumOf { it.bytes }, home.reclaimBytes)
        assertEquals(buckets.sumOf { it.count }, home.reclaimItems)
        assertTrue(home.reclaimBytes >= 0)
    }

    /** Start here is the Free Up Space tool with the largest positive count, and none when that group is empty. */
    @Test
    fun startHereIsTheBiggestFreeUpSpacePile() = forAll { random, _ ->
        val counts = CleanupTool.entries.filter { random.nextBoolean() }.associateWith { random.nextInt(0, 5) }
        val home = CleanupHome(counts, 0, 0)
        val pile = counts.filterKeys { it.category == ToolCategory.FreeUpSpace }.filterValues { it > 0 }
        val start = home.startHere
        if (pile.isEmpty()) {
            assertEquals(null, start)
        } else {
            assertEquals(ToolCategory.FreeUpSpace, start?.category)
            assertEquals(pile.values.max(), counts[start])
        }
    }
}
