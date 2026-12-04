package com.sakshammittal.tidybyte.feature.cleanup.common

import com.sakshammittal.tidybyte.fakes.mediaItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** iOS `BestAssetSelector` order (PRD §3.0): burst pick, favorite, pixels, newer date, smaller key. */
class KeeperLadderTest {
    @Test
    fun burstPickWinsOverEverythingElse() {
        val pick = mediaItem(1)
        val favorite = mediaItem(2, isFavorite = true)
        assertEquals(pick, KeeperLadder.best(listOf(favorite, pick)) { if (it == pick) 1 else 0 })
    }

    @Test
    fun favoriteWinsOverMorePixels() {
        val big = mediaItem(1).copy(width = 8000, height = 6000)
        val favorite = mediaItem(2, isFavorite = true)
        assertEquals(favorite, KeeperLadder.best(listOf(big, favorite)))
    }

    @Test
    fun morePixelsWinOverANewerDate() {
        val big = mediaItem(1, dateTakenMs = 1).copy(width = 8000, height = 6000)
        val newer = mediaItem(2, dateTakenMs = 99)
        assertEquals(big, KeeperLadder.best(listOf(newer, big)))
    }

    @Test
    fun newerDateWinsThenSmallerKey() {
        val older = mediaItem(1, dateTakenMs = 1)
        val newer = mediaItem(2, dateTakenMs = 2)
        assertEquals(newer, KeeperLadder.best(listOf(older, newer)))
        val a = mediaItem(7, dateTakenMs = 5)
        val b = mediaItem(30, dateTakenMs = 5)
        assertEquals(a, KeeperLadder.best(listOf(b, a)))
        assertEquals(a, KeeperLadder.best(listOf(a, b)))
    }

    @Test
    fun emptyGroupHasNoKeeper() = assertNull(KeeperLadder.best(emptyList()))
}
