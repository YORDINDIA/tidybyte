package com.sakshammittal.tidybyte.fakes

import com.sakshammittal.tidybyte.core.data.prefs.Preferences
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.sakshammittal.tidybyte.core.media.api.MediaItem
import java.io.File
import kotlinx.coroutines.CoroutineScope

/** A [MediaItem] with test defaults: a camera JPEG of 1 MB on `external_primary`. */
fun mediaItem(
    id: Long,
    displayName: String = "IMG_$id.jpg",
    relativePath: String = "DCIM/Camera/",
    mimeType: String = "image/jpeg",
    sizeBytes: Long = 1_000_000,
    dateTakenMs: Long? = id * 1000,
    dateModifiedMs: Long = id * 1000,
    isFavorite: Boolean = false,
    volume: String = "external_primary",
) = MediaItem(
    id = id,
    volume = volume,
    displayName = displayName,
    relativePath = relativePath,
    bucketId = relativePath.hashCode().toLong(),
    bucketName = relativePath.trimEnd('/').substringAfterLast('/'),
    mimeType = mimeType,
    sizeBytes = sizeBytes,
    dateTakenMs = dateTakenMs,
    dateModifiedMs = dateModifiedMs,
    width = 4000,
    height = 3000,
    orientation = 0,
    durationMs = if (mimeType.startsWith("video/")) 10_000 else 0,
    isFavorite = isFavorite,
    generationModified = id,
)

/** A [Preferences] on a real DataStore file in [dir]. Cancel [scope] after the test. */
fun testPreferences(dir: File, scope: CoroutineScope) = Preferences(
    PreferenceDataStoreFactory.create(scope = scope, produceFile = { File(dir, "test.preferences_pb") }),
)
