package com.sakshammittal.tidybyte.feature.storage

import com.sakshammittal.tidybyte.core.data.db.StorageSnapshot
import com.sakshammittal.tidybyte.core.media.api.MediaItem
import com.sakshammittal.tidybyte.core.work.snapshot.DeviceStorage
import com.sakshammittal.tidybyte.fakes.mediaItem

/** A library with one of each kind: two screenshots, a camera photo, an undated photo and a 300 MB video. */
internal val storageLibrary: List<MediaItem> = listOf(
    mediaItem(1, "Screenshot_1.png", "Pictures/Screenshots/", "image/png", 2_000_000, dateTakenMs = 1_700_000_000_000),
    mediaItem(2, "Screenshot_2.png", "Pictures/Screenshots/", "image/png", 2_000_000, dateTakenMs = 1_750_000_000_000),
    mediaItem(3, "PXL_3.MP.jpg", "DCIM/Camera/", "image/jpeg", 4_000_000, dateTakenMs = 1_750_000_000_000),
    mediaItem(4, "IMG_4.jpg", "DCIM/Camera/", "image/jpeg", 12_000_000, dateTakenMs = null),
    mediaItem(5, "VID_5.mp4", "Movies/", "video/mp4", 300_000_000, dateTakenMs = 1_700_000_000_000),
)

internal val storageDevice = DeviceStorage(totalBytes = 128_000_000_000, freeBytes = 40_000_000_000)

internal fun snapshot(day: Long, bytes: Long) = StorageSnapshot(
    day = day,
    capturedAt = day * 86_400_000L,
    usedBytes = bytes,
    totalBytes = 128_000_000_000,
    photoBytes = bytes,
    videoBytes = 0,
    screenshotBytes = 0,
    motionPhotoBytes = 0,
    otherBytes = 0,
    reclaimableBytes = 0,
)
