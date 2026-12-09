package com.sakshammittal.tidybyte.feature.storage

import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Test

/** AND-37: "Where your storage goes" by year (Unknown last) and by source (each item in one row). */
class StorageBucketerTest {
    @Test
    fun byYearIsNewestFirstWithUnknownLast() {
        val rows = StorageBucketer.byYear(storageLibrary, ZoneOffset.UTC)
        assertEquals(listOf("2025", "2023", StorageBucketer.UNKNOWN), rows.map { it.key })
        // 2025: the two photos of June 2025. 2023: the screenshot and the video. Unknown: the undated photo.
        assertEquals(listOf(2, 2, 1), rows.map { it.count })
        assertEquals(listOf(6_000_000L, 302_000_000L, 12_000_000L), rows.map { it.bytes })
    }

    @Test
    fun bySourceCountsEachItemOnce() {
        val rows = StorageBucketer.bySource(storageLibrary)
        assertEquals(
            listOf(StorageBucketer.CAMERA, StorageBucketer.SCREENSHOTS, StorageBucketer.UNKNOWN),
            rows.map { it.key },
        )
        assertEquals(listOf(16_000_000L, 4_000_000L, 300_000_000L), rows.map { it.bytes })
        assertEquals(storageLibrary.sumOf { it.sizeBytes }, rows.sumOf { it.bytes })
    }

    @Test
    fun rowKeysHoldEveryItemOnce() {
        val rows = StorageBucketer.bySource(storageLibrary)
        assertEquals(rows.map { it.count }, rows.map { it.keys.size })
        assertEquals(storageLibrary.map { it.key }.toSet(), rows.flatMap { it.keys }.toSet())
    }

    @Test
    fun emptyLibraryHasNoRows() {
        assertEquals(emptyList<StorageGroup>(), StorageBucketer.byYear(emptyList()))
        assertEquals(emptyList<StorageGroup>(), StorageBucketer.bySource(emptyList()))
    }
}
