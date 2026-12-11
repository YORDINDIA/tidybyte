package com.sakshammittal.tidybyte.core.work.snapshot

import android.app.usage.StorageStatsManager
import android.content.Context
import android.os.storage.StorageManager
import com.sakshammittal.tidybyte.core.media.api.MediaItem
import com.sakshammittal.tidybyte.core.media.api.MediaQueries
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Size of the main storage volume. */
data class DeviceStorage(val totalBytes: Long, val freeBytes: Long) {
    val usedBytes: Long get() = (totalBytes - freeBytes).coerceAtLeast(0)
}

/** Reads [DeviceStorage]. A seam, so JVM tests need no `StorageStatsManager`. */
fun interface DeviceStorageSource {
    suspend fun read(): DeviceStorage
}

/** `StorageStatsManager` total and free bytes for `StorageManager.UUID_DEFAULT` (PRD §4.1). */
class StatsManagerStorage(private val context: Context) : DeviceStorageSource {
    override suspend fun read(): DeviceStorage = withContext(Dispatchers.IO) {
        val stats = context.getSystemService(StorageStatsManager::class.java)
        DeviceStorage(stats.getTotalBytes(StorageManager.UUID_DEFAULT), stats.getFreeBytes(StorageManager.UUID_DEFAULT))
    }
}

/** The five non-overlapping byte categories of [LibraryStats]. */
enum class LibraryKind { Photo, Video, Screenshot, MotionPhoto, Other }

/**
 * One roll-up of the library for the daily snapshot, the widget and the Storage dashboard (iOS
 * `MediaLibraryStats`), so the three never disagree. The five byte categories do not overlap and sum to
 * [mediaBytes].
 */
data class LibraryStats(
    val device: DeviceStorage,
    val photoBytes: Long,
    val videoBytes: Long,
    val screenshotBytes: Long,
    val motionPhotoBytes: Long,
    val otherBytes: Long,
    val screenshotCount: Int,
    /** Items at or above the threshold, except screenshots, which have their own row (iOS APP-12). */
    val largeFileCount: Int,
    val largeFileBytes: Long,
    val savedFromAppBytes: Long,
    /** The "You Could Free" wins. */
    val buckets: List<ReclaimBucket>,
) {
    val mediaBytes: Long get() = photoBytes + videoBytes + screenshotBytes + motionPhotoBytes + otherBytes

    val reclaimableBytes: Long get() = buckets.sumOf { it.bytes }

    companion object {
        /** The category [build] counts [item] in. */
        fun kindOf(item: MediaItem): LibraryKind = when {
            item.isVideo -> LibraryKind.Video
            MediaQueries.isScreenshot(item) -> LibraryKind.Screenshot
            MediaQueries.isMotionPhoto(item) -> LibraryKind.MotionPhoto
            item.mimeType.startsWith("image/") -> LibraryKind.Photo
            else -> LibraryKind.Other
        }

        fun build(items: List<MediaItem>, largeFileThresholdBytes: Long, device: DeviceStorage): LibraryStats {
            var photo = 0L
            var video = 0L
            var screenshot = 0L
            var motion = 0L
            var other = 0L
            var screenshotCount = 0
            var largeCount = 0
            var largeBytes = 0L
            var saved = 0L
            for (item in items) {
                val size = item.sizeBytes
                val isScreenshot = MediaQueries.isScreenshot(item)
                when (kindOf(item)) {
                    LibraryKind.Video -> video += size
                    LibraryKind.Screenshot -> {
                        screenshot += size
                        screenshotCount++
                    }
                    LibraryKind.MotionPhoto -> motion += size
                    LibraryKind.Photo -> photo += size
                    LibraryKind.Other -> other += size
                }
                if (size >= largeFileThresholdBytes && !isScreenshot) {
                    largeCount++
                    largeBytes += size
                }
                if (MediaQueries.isSavedFromApp(item)) saved += size
            }
            return LibraryStats(
                device = device,
                photoBytes = photo,
                videoBytes = video,
                screenshotBytes = screenshot,
                motionPhotoBytes = motion,
                otherBytes = other,
                screenshotCount = screenshotCount,
                largeFileCount = largeCount,
                largeFileBytes = largeBytes,
                savedFromAppBytes = saved,
                buckets = ReclaimBucketer.buckets(items, largeFileThresholdBytes),
            )
        }
    }
}
