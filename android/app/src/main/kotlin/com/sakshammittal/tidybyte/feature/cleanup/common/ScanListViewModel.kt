package com.sakshammittal.tidybyte.feature.cleanup.common

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import com.sakshammittal.tidybyte.core.data.api.Saved
import com.sakshammittal.tidybyte.core.data.api.ScanRepository
import com.sakshammittal.tidybyte.core.media.api.AccessRepository
import com.sakshammittal.tidybyte.core.media.api.CleanupTool
import com.sakshammittal.tidybyte.core.media.api.MediaAccess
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
 * An [ItemListViewModel] on the saved result of a scan that lists single items (Blurry and Smart Categories). The list is the result's items without the ones a delete removed (until a Restore) and, under full
 * access, without the ones that left the library (SAFE-17). A new result clears the marks; the result the marks belong
 * to keeps them (SAFE-13). [itemsOf] gives the items of a result.
 */
abstract class ScanListViewModel<R : Any>(
    private val handle: SavedStateHandle,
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
) : ItemListViewModel(handle, flow, tool, appScope, defaultSort) {
    private val savedState = MutableStateFlow<Saved<R>?>(null)
    private val loaded = MutableStateFlow(false)

    /** The saved result; null while there is none. */
    val saved: StateFlow<Saved<R>?> = savedState.asStateFlow()

    /** Not in the library on the last check (full access only, SAFE-17). */
    private var gone = emptySet<String>()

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
                    gone = emptySet()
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
        publish(savedState.value?.value?.let(itemsOf)?.filter { it.key !in deleted && it.key !in gone }?.map { it.item() })
    }

    /** Reads the result's keys again under full access; the ones not found left the library. A read the provider could not answer changes nothing. */
    private suspend fun prune() {
        val result = savedState.value?.value ?: return
        if (access.state.value.media != MediaAccess.Full) return
        val keys = itemsOf(result).map { it.key }
        val missing = keys.toSet() - (media.itemsForReconciliation(keys) ?: return).keys
        if (missing == gone) return
        gone = missing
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
    private fun recordCount() = scans.recordCount(tool, items.value.orEmpty().size)

    private companion object {
        const val RESULT_AT = "scan.resultAt"
    }
}
