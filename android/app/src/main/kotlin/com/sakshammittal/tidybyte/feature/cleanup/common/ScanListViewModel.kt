package com.sakshammittal.tidybyte.feature.cleanup.common

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import com.sakshammittal.tidybyte.core.data.api.Saved
import com.sakshammittal.tidybyte.core.data.api.ScanRepository
import com.sakshammittal.tidybyte.core.media.api.AccessRepository
import com.sakshammittal.tidybyte.core.media.api.CleanupTool
import com.sakshammittal.tidybyte.core.media.api.MediaAccess
import com.sakshammittal.tidybyte.core.media.api.MediaItem
import com.sakshammittal.tidybyte.core.media.api.MediaRepository
import com.sakshammittal.tidybyte.core.media.delete.CleanupDeleteFlow
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.serialization.KSerializer

/**
 * An [ItemListViewModel] on the saved result of a scan that lists single items (Blurry, Smart Categories and Text
 * Photos). The list is the result's items without the ones a delete removed (until a Restore) and without the stale
 * ones: by default, under full access, the ones that left the library (SAFE-17). A new result clears the marks; the
 * result the marks belong to keeps them (SAFE-13). [itemsOf] gives the items of a result.
 *
 * [isStale] replaces the default rule: it gets a saved item, the library's item now (null when the library did not
 * return it) and whether access is full, and it runs under partial access too. It must not read the subclass: the first
 * result can arrive while the subclass is still being built. [liveCount] has the same limit.
 */
abstract class ScanListViewModel<R : Any>(
    protected val handle: SavedStateHandle,
    protected val scans: ScanRepository,
    protected val media: MediaRepository,
    private val access: AccessRepository,
    flow: CleanupDeleteFlow,
    private val tool: CleanupTool,
    appScope: CoroutineScope,
    defaultSort: ItemSort,
    stamp: String,
    serializer: KSerializer<R>,
    private val itemsOf: (R) -> List<SavedItem>,
    private val isStale: ((saved: SavedItem, now: MediaItem?, full: Boolean) -> Boolean)? = null,
) : ItemListViewModel(handle, flow, tool, appScope, defaultSort) {
    private val savedState = MutableStateFlow<Saved<R>?>(null)
    private val loaded = MutableStateFlow(false)

    /** The saved result; null while there is none. */
    val saved: StateFlow<Saved<R>?> = savedState.asStateFlow()

    /** Stale on the last check: by default, not in the library under full access (SAFE-17). */
    private var stale = emptySet<String>()

    /** Trashed or dropped by this tool's delete, until a Restore. */
    // shortcut: kept in memory as in GroupToolState, so under partial access a new screen (or process death) shows the
    // trashed photos again until a rescan; save the deleted keys with the result if QA hits it.
    private var deleted = emptySet<String>()

    /** For `rememberToolPhase`: nothing until the saved result is read, then the live item count or null. */
    val resultCount: Flow<Int?> = combine(loaded, items) { loaded, items -> loaded to items?.size }.filter { it.first }.map { it.second }

    init {
        viewModelScope.launch {
            scans.result(tool, stamp, serializer).collect { result ->
                if (result != null && handle.get<Long>(RESULT_AT) != result.savedAt) {
                    handle[RESULT_AT] = result.savedAt
                    stale = emptySet()
                    deleted = emptySet()
                    clearMarks()
                }
                savedState.value = result
                republish()
                loaded.value = true
                prune()
            }
        }
        viewModelScope.launch { media.changes.collect { prune() } }
        // A grant of full access makes "gone" knowable again.
        viewModelScope.launch { access.state.collect { if (it.media == MediaAccess.Full) prune() } }
    }

    private fun republish() {
        publish(savedState.value?.value?.let(itemsOf)?.filter { it.key !in deleted && it.key !in stale }?.map { it.item() })
    }

    /** Reads the result's keys again and hides the stale ones. Without [isStale], only full access can tell. */
    private suspend fun prune() {
        val result = savedState.value?.value ?: return
        val full = access.state.value.media == MediaAccess.Full
        if (!full && isStale == null) return
        val saved = itemsOf(result)
        val now = media.items(saved.map { it.key })
        val found = saved.filter { isStale?.invoke(it, now[it.key], full) ?: (it.key !in now) }.mapTo(HashSet()) { it.key }
        if (found == stale) return
        stale = found
        republish()
        recordCount()
    }

    override fun removed(keys: Set<String>) {
        deleted = deleted + keys
        republish()
        recordCount()
    }

    override fun restored(keys: Set<String>) {
        deleted = deleted - keys
        republish()
        recordCount()
    }

    /** A count from the live list: it survives the library change a delete causes (iOS `ScanResults.record`). */
    protected fun recordCount() = scans.recordCount(tool, liveCount())

    /** The count to record; the live list by default. */
    protected open fun liveCount(): Int = items.value.orEmpty().size

    private companion object {
        const val RESULT_AT = "scan.resultAt"
    }
}
