package com.sakshammittal.tidybyte.core.media.api

import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow

/** One debounced (500 ms) batch of library changes. `versionChanged` = `MediaStore.getVersion()` changed: keys may be stale. */
data class LibraryChange(
    val epoch: Int,
    val removedKeys: Set<String>,
    val changedKeys: Set<String>,
    val versionChanged: Boolean,
)

/** A folder the app shows as an album. `pendingOnly` = only queued moves target it; no file is there yet. */
data class Album(
    val relativePath: String,
    val name: String,
    val count: Int,
    val coverKey: String?,
    val pendingOnly: Boolean = false,
)

/** Reads MediaStore images and videos (not pending, not trashed). Under partial access a missing key is not a deleted key. */
interface MediaRepository {
    /** Bumps on every [LibraryChange]; the iOS `LibraryChangeMonitor.generation`. */
    val epoch: StateFlow<Int>
    val changes: SharedFlow<LibraryChange>

    /** One cursor on the IO dispatcher. Returns exactly the items [MediaQuery.matches] accepts, in its sort. */
    suspend fun query(query: MediaQuery): List<MediaItem>

    /** The items still present, by key. Absent = gone or not visible. */
    suspend fun items(keys: Collection<String>): Map<String, MediaItem>

    /** Visible items. Tells "the filter ran out" apart from "the library is not visible". */
    suspend fun count(): Int

    /** Folders with media, plus queued-move targets with `pendingOnly = true`. */
    suspend fun albums(): List<Album>

    /** On resume: compares the saved version and generations, and emits what changed while unobserved. */
    suspend fun sync()
}
