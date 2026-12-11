package com.sakshammittal.tidybyte.feature.storage

import com.sakshammittal.tidybyte.core.media.api.MediaItem
import com.sakshammittal.tidybyte.core.media.api.MediaQueries
import java.time.Instant
import java.time.ZoneId

/**
 * One row of "Where your storage goes". [key] is a year or a [StorageBucketer] source key; [keys] are its items.
 * [sizeUnknown] is true when one of them has no size, so the row shows "Size unknown" (SAFE-19).
 */
data class StorageGroup(val key: String, val count: Int, val bytes: Long, val keys: List<String>, val sizeUnknown: Boolean = false) {
    internal constructor(key: String, items: List<MediaItem>) :
        this(key, items.size, items.sumOf { it.sizeBytes }, items.map { it.key }, items.any { it.sizeBytes <= 0 })
}

/** The "Where your storage goes" rows (iOS `StorageDashboardViewModel`, by-year and by-source). */
object StorageBucketer {
    const val UNKNOWN = "unknown"
    const val CAMERA = "camera"
    const val SAVED_FROM_APPS = "savedFromApps"
    const val SCREENSHOTS = "screenshots"

    /** Newest year first, Unknown last. An item with no date taken is Unknown. */
    fun byYear(items: List<MediaItem>, zone: ZoneId = ZoneId.systemDefault()): List<StorageGroup> =
        items.groupBy { item -> item.dateTakenMs?.let { Instant.ofEpochMilli(it).atZone(zone).year.toString() } ?: UNKNOWN }
            .map { (key, group) -> StorageGroup(key, group) }
            .sortedWith(compareBy<StorageGroup> { it.key == UNKNOWN }.thenByDescending { it.key })

    /** Screenshots, then Saved from Apps, then Camera (`DCIM/`), then Unknown. The first match wins, so no item counts twice. */
    fun bySource(items: List<MediaItem>): List<StorageGroup> {
        val sources = items.groupBy { item ->
            when {
                MediaQueries.isScreenshot(item) -> SCREENSHOTS
                MediaQueries.isSavedFromApp(item) -> SAVED_FROM_APPS
                item.relativePath.startsWith("DCIM/", ignoreCase = true) -> CAMERA
                else -> UNKNOWN
            }
        }
        return listOf(CAMERA, SAVED_FROM_APPS, SCREENSHOTS, UNKNOWN).mapNotNull { key ->
            sources[key]?.let { StorageGroup(key, it) }
        }
    }
}
