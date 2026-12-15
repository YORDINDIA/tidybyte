package com.sakshammittal.tidybyte.feature.cleanup.chatmedia

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import com.sakshammittal.tidybyte.core.data.prefs.PrefKeys
import com.sakshammittal.tidybyte.core.data.prefs.Preferences
import com.sakshammittal.tidybyte.core.media.api.Album
import com.sakshammittal.tidybyte.core.media.api.CleanupTool
import com.sakshammittal.tidybyte.core.media.api.MediaItem
import com.sakshammittal.tidybyte.core.media.api.MediaQueries
import com.sakshammittal.tidybyte.core.media.api.MediaQueries.DEFAULT_CHAT_BUCKETS
import com.sakshammittal.tidybyte.core.media.api.MediaQueries.chatBucket
import com.sakshammittal.tidybyte.core.media.api.MediaQueries.chatBucketName
import com.sakshammittal.tidybyte.core.media.api.MediaRepository
import com.sakshammittal.tidybyte.core.media.delete.CleanupDeleteFlow
import com.sakshammittal.tidybyte.feature.cleanup.common.ItemSort
import com.sakshammittal.tidybyte.feature.cleanup.common.ItemToolViewModel
import com.sakshammittal.tidybyte.feature.cleanup.common.MediaFilter
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** The `chatAlbumIDs` setting as a list: null = the PRD defaults; a saved list in a stable order. */
private fun Set<String>?.entries(): List<String> = this?.sorted() ?: DEFAULT_CHAT_BUCKETS

/**
 * Chat Media (PRD §3.2, iOS `MediaCleanerViewModel` for `.chatMedia`): the files in the chat buckets, grouped by bucket,
 * Largest first. The query runs again on each library change and when `chatAlbumIDs` changes. The bucket, the media
 * filter, the sort, the marks and the open Albums dialog live in [handle] (SAFE-13).
 */
class ChatMediaViewModel(
    private val handle: SavedStateHandle,
    private val media: MediaRepository,
    flow: CleanupDeleteFlow,
    appScope: CoroutineScope,
    private val preferences: Preferences,
) : ItemToolViewModel(handle, media, flow, TOOL, appScope, ItemSort.Largest, MediaQueries.all, filter = { items ->
    val entries = preferences.settings.first().chatAlbumIDs.entries()
    items.filter { chatBucket(it, entries) != null }
}) {
    /** The bucket entries: the setting, or the defaults. */
    val entries: StateFlow<List<String>> =
        preferences.settings.map { it.chatAlbumIDs.entries() }.distinctUntilChanged().eagerly(DEFAULT_CHAT_BUCKETS)

    /** The buckets with files, in entry order, with their counts. */
    val buckets: StateFlow<List<Pair<String, Int>>> = combine(items, entries) { items, entries ->
        val counts = items.orEmpty().groupingBy { chatBucket(it, entries) }.eachCount()
        entries.mapNotNull { entry -> counts[entry]?.let { entry to it } }
    }.eagerly(emptyList())

    /** The open bucket; null = All albums, also when the chosen one has no files left. */
    val bucket: StateFlow<String?> = combine(handle.getStateFlow<String?>(BUCKET, null), buckets) { chosen, buckets ->
        chosen?.takeIf { entry -> buckets.any { it.first == entry } }
    }.eagerly(null)

    val filter: StateFlow<MediaFilter> = handle.getStateFlow(FILTER, MediaFilter.All)

    override val visible: StateFlow<List<MediaItem>?> = combine(items, entries, bucket, filter, sort) { items, entries, bucket, filter, sort ->
        items?.let {
            val inBucket = it.filter { item -> chatBucket(item, entries).let { found -> found != null && (bucket == null || found == bucket) } }
            sort.sort(filter.apply(inBucket))
        }
    }.eagerly(null)

    private val albumList = MutableStateFlow<List<Album>?>(null)
    private var albumJob: Job? = null
    private val albumFailure = MutableStateFlow(false)
    val albumReadFailed = albumFailure.asStateFlow()

    /** The folders the Albums dialog lists; null while they are read. */
    val albums: StateFlow<List<Album>?> = albumList.asStateFlow()

    /** The Albums dialog's checked `RELATIVE_PATH` values; null while the dialog is closed. */
    val albumsDraft: StateFlow<List<String>?> = handle.getStateFlow<ArrayList<String>?>(DRAFT, null)

    init {
        viewModelScope.launch {
            preferences.settings.map { it.chatAlbumIDs }.distinctUntilChanged().drop(1).collect { reload() }
        }
        // The dialog was open before a process death: list the folders again.
        if (albumsDraft.value != null) openAlbums()
    }

    fun setBucket(entry: String?) {
        handle[BUCKET] = entry
    }

    fun setFilter(filter: MediaFilter) {
        handle[FILTER] = filter
        // Photos have no length (iOS `MediaCleanerViewModel.mediaFilter`).
        if (filter == MediaFilter.Photos && sort.value == ItemSort.Longest) setSort(ItemSort.Largest)
    }

    /** Opens the Albums dialog with every folder that holds chat media checked. */
    fun openAlbums() {
        if (albumJob?.isActive == true) return
        albumFailure.value = false
        albumJob = viewModelScope.launch {
            try {
                val albums = media.albums().filterNot { it.pendingOnly }
                albumList.value = albums
                // A restored dialog already has the user's unchecked and checked folders.
                if (albumsDraft.value == null) {
                    val entries = entries.value
                    val checked = albums.filter { chatBucket(it.relativePath, chatBucketName(it.relativePath), entries) != null }
                    handle[DRAFT] = ArrayList(checked.map { it.relativePath })
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                albumFailure.value = true
            }
        }
    }

    fun toggleAlbum(relativePath: String) {
        val draft = albumsDraft.value ?: return
        handle[DRAFT] = ArrayList(if (relativePath in draft) draft - relativePath else draft + relativePath)
    }

    fun cancelAlbums() {
        albumJob?.cancel()
        albumFailure.value = false
        handle[DRAFT] = null
        albumList.value = null
    }

    /** Done: the checked folders become `chatAlbumIDs`; the list shows All albums. An empty set chooses no folder. */
    fun saveAlbums() {
        if (albumList.value == null || albumFailure.value) return
        val draft = albumsDraft.value ?: return
        handle[DRAFT] = null
        albumList.value = null
        handle[BUCKET] = null
        viewModelScope.launch { preferences.set(PrefKeys.chatAlbumIDs, draft.toSet()) }
    }

    private fun <T> Flow<T>.eagerly(initial: T) = stateIn(viewModelScope, SharingStarted.Eagerly, initial)

    companion object {
        val TOOL = CleanupTool.ChatMedia
        private const val BUCKET = "chat.bucket"
        private const val FILTER = "chat.filter"
        private const val DRAFT = "chat.albumsDraft"
    }
}
