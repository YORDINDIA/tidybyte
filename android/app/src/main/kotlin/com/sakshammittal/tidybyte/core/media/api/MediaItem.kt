package com.sakshammittal.tidybyte.core.media.api

import android.content.ContentUris
import android.net.Uri
import android.provider.MediaStore

/**
 * One image or video row of `MediaStore.Files`, read from one cursor row.
 * Keys are `<volume>:<_ID>`; re-checked against `asset_fingerprint` before any trash or move.
 */
data class MediaItem(
    /** `_ID`. Valid only while `MediaStore.getVersion()` is unchanged. */
    val id: Long,
    /** `VOLUME_NAME`, for example `external_primary`. */
    val volume: String,
    val displayName: String,
    /** `RELATIVE_PATH` with its trailing slash, for example `DCIM/Camera/`. */
    val relativePath: String,
    val bucketId: Long,
    val bucketName: String,
    val mimeType: String,
    /** `SIZE` in bytes. 0 means unknown (SAFE-19). */
    val sizeBytes: Long,
    /** `DATE_TAKEN` in ms, or null when MediaStore has none. */
    val dateTakenMs: Long?,
    /** `DATE_MODIFIED` in ms. */
    val dateModifiedMs: Long,
    val width: Int,
    val height: Int,
    val orientation: Int,
    /** `DURATION` in ms; 0 for images. */
    val durationMs: Long,
    val isFavorite: Boolean,
    /** `GENERATION_MODIFIED`. Part of the thumbnail cache key, so an edited item never shows a stale thumbnail. */
    val generationModified: Long,
) {
    /** The asset key that every store and every layer boundary uses. */
    val key: String get() = "$volume:$id"

    val isVideo: Boolean get() = mimeType.startsWith("video/")

    /** The date the app sorts and filters by: `DATE_TAKEN`, else `DATE_MODIFIED` (PRD §1.2). */
    val dateMs: Long get() = dateTakenMs ?: dateModifiedMs

    /**
     * The URI for consent requests and reads. PENDING SP1/SP3: report 04 says `create*Request` rejects
     * `MediaStore.Files` URIs, PRD §1.1 names the Files URI. Change only this property if a spike disagrees.
     */
    val uri: Uri
        get() = ContentUris.withAppendedId(
            if (isVideo) MediaStore.Video.Media.getContentUri(volume) else MediaStore.Images.Media.getContentUri(volume),
            id,
        )
}

/** Which media a query returns. */
enum class MediaKind { Any, Image, Video }

/** Sort order of a query. `LargestFirst` puts unknown sizes (0) last (SAFE-19). Ties fall back to newest first. */
enum class MediaSort(val comparator: Comparator<MediaItem>) {
    NewestFirst(compareByDescending<MediaItem> { it.dateMs }.thenByDescending { it.id }),
    OldestFirst(compareBy<MediaItem> { it.dateMs }.thenBy { it.id }),
    LargestFirst(
        compareBy<MediaItem> { it.sizeBytes <= 0 }
            .thenByDescending { it.sizeBytes }
            .thenByDescending { it.dateMs }
            .thenByDescending { it.id },
    ),
}
