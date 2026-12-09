package com.sakshammittal.tidybyte.feature.storage

import android.content.Context
import android.database.Cursor
import android.provider.MediaStore
import android.provider.MediaStore.MediaColumns
import com.sakshammittal.tidybyte.core.media.api.MediaItem
import com.sakshammittal.tidybyte.core.media.store.MEDIA_ARGS
import com.sakshammittal.tidybyte.core.media.store.MEDIA_SELECTION
import com.sakshammittal.tidybyte.core.media.store.MediaStoreRepository
import com.sakshammittal.tidybyte.core.media.store.queryFiles
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** A trashed photo or video. [expiresAtSec] is `DATE_EXPIRES` in epoch seconds, or null when the row has none. */
data class TrashedItem(val item: MediaItem, val expiresAtSec: Long?)

/** The trashed rows that the app can see (SP1: a fresh process lists them with `MATCH_ONLY`). */
interface TrashedItems {
    /** Soonest expiry first; rows without an expiry last. */
    suspend fun list(): List<TrashedItem>
}

/** `MediaStore.Files` rows with `MATCH_ONLY` on every external volume. */
class MediaStoreTrash(private val context: Context) : TrashedItems {
    override suspend fun list(): List<TrashedItem> = withContext(Dispatchers.IO) {
        val projection = MediaStoreRepository.ITEM_COLUMNS + MediaColumns.DATE_EXPIRES
        MediaStore.getExternalVolumeNames(context).flatMap { volume ->
            context.contentResolver.queryFiles(volume, projection, MEDIA_SELECTION, MEDIA_ARGS, MediaStore.MATCH_ONLY)
                ?.use { it.toTrashed(volume) }.orEmpty()
        }.sortedBy { it.expiresAtSec ?: Long.MAX_VALUE }
    }

    // shortcut: copies the row mapping of MediaStoreRepository (private there) plus DATE_EXPIRES at index 15. A
    // MediaRepository.trashed() CR replaces this copy; keep the two in step until then.
    private fun Cursor.toTrashed(volume: String): List<TrashedItem> {
        val out = ArrayList<TrashedItem>(count)
        while (moveToNext()) {
            val item = MediaItem(
                id = getLong(0),
                volume = volume,
                displayName = getString(1).orEmpty(),
                relativePath = getString(2).orEmpty(),
                bucketId = getLong(3),
                bucketName = getString(4).orEmpty(),
                mimeType = getString(5).orEmpty(),
                sizeBytes = getLong(6),
                dateTakenMs = if (isNull(7)) null else getLong(7),
                dateModifiedMs = getLong(8) * 1000,
                width = getInt(9),
                height = getInt(10),
                orientation = getInt(11),
                durationMs = getLong(12),
                isFavorite = getInt(13) == 1,
                generationModified = getLong(14),
            )
            out += TrashedItem(item, if (isNull(15)) null else getLong(15))
        }
        return out
    }
}
