package com.sakshammittal.tidybyte.core.media.api

import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow

/** One debounced (500 ms) batch of library changes. `versionChanged` = `MediaStore.getVersion()` changed: keys may be stale. */
data class LibraryChange(
    val epoch: Int,
    val removedKeys: Set<String>,
    val changedKeys: Set<String>,
    val versionChanged: Boolean,
    /** A partial selection shrank; no missing key is reported as a deletion. */
    val visibilityChanged: Boolean = false,
)

/** A folder the app shows as an album. `pendingOnly` = only queued moves target it; no file is there yet. */
data class Album(
    val relativePath: String,
    val name: String,
    val count: Int,
    val coverKey: String?,
    val pendingOnly: Boolean = false,
)

/**
 * The library change feed (iOS `LibraryChangeMonitor`): a `ContentObserver` debounced to 500 ms, plus a
 * version and generation check on resume. On a version change it runs `AssetKeyGuard.onVersionChanged()`
 * before it emits, so no listener acts on a stale key.
 */
interface LibraryChangeSource {
    /** Bumps on every [LibraryChange]; the iOS `LibraryChangeMonitor.generation`. */
    val epoch: StateFlow<Int>
    val changes: SharedFlow<LibraryChange>

    /** Current read scope, when known. Consumers must not infer full access in its absence. */
    val accessState: StateFlow<AccessState>? get() = null

    /** On resume: compares the saved version and generations, and emits what changed while unobserved. */
    suspend fun sync()
}

/** Reads MediaStore images and videos (not pending, not trashed). Under partial access a missing key is not a deleted key. */
interface MediaRepository : LibraryChangeSource {

    /** One cursor on the IO dispatcher. Returns exactly the items [MediaQuery.matches] accepts, in its sort. */
    suspend fun query(query: MediaQuery): List<MediaItem>

    /** Complete library snapshot for a destructive remap; null when a required volume or read is unavailable. */
    suspend fun queryForReconciliation(query: MediaQuery, requiredKeys: Collection<String>): List<MediaItem>? = query(query)

    /** The items still present, by key. Absent = gone or not visible. */
    suspend fun items(keys: Collection<String>): Map<String, MediaItem>

    /** For decisions that remove local state: null means the provider could not confirm present or missing. */
    suspend fun itemsForReconciliation(keys: Collection<String>): Map<String, MediaItem>? = items(keys)

    /** Visible items. Tells "the filter ran out" apart from "the library is not visible". */
    suspend fun count(): Int

    /** Folders with media, plus queued-move targets with `pendingOnly = true`. */
    suspend fun albums(): List<Album>

    /** Trashed images and videos that this app can see, soonest expiry first (`MATCH_ONLY`). */
    suspend fun trashed(): List<TrashedItem>
}
