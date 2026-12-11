package com.sakshammittal.tidybyte.feature.cleanup.common

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import com.sakshammittal.tidybyte.core.data.api.Saved
import com.sakshammittal.tidybyte.core.data.api.ScanRepository
import com.sakshammittal.tidybyte.core.media.api.AccessRepository
import com.sakshammittal.tidybyte.core.media.api.CleanupTool
import com.sakshammittal.tidybyte.core.media.api.LibraryChange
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
 * Photos). The list is the result's items without the ones a delete removed (until a Restore) and without the [stale]
 * ones: by default, under full access, the ones that left the library (SAFE-17). A new result clears the marks; the
 * result the marks belong to keeps them (SAFE-13). [itemsOf] gives the items of a result.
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
) : ItemListViewModel(handle, flow, tool, appScope, defaultSort) {
    private val savedState = MutableStateFlow<Saved<R>?>(null)
    private val loaded = MutableStateFlow(false)

    /** The saved result; null while there is none. */
    val saved: StateFlow<Saved<R>?> = savedState.asStateFlow()

    /** [stale] on the last check of each item. */
    private var gone = emptySet<String>()

    /** The library epoch [gone] is current to; null = read everything on the next change. */
    private var readEpoch: Int? = null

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
        viewModelScope.launch { media.changes.collect { changed(it) } }
        // A grant of full access makes "gone" knowable again.
        viewModelScope.launch { access.state.collect { if (it.media == MediaAccess.Full) prune() } }
    }

    private fun republish() {
        publish(savedState.value?.value?.let(itemsOf)?.filter { it.key !in deleted && it.key !in gone }?.map { it.item() })
    }

    /**
     * True when [stale] can find an item without full access, so the library is read under partial access too. A getter:
     * the base `init` can prune before a subclass has set its fields.
     */
    protected open val checksWithoutFullAccess: Boolean get() = false

    /**
     * The saved [items] to leave out, given [now], what the library returned for them by key. By default the ones not
     * found under [full] access: under partial access a missing key is not gone (SAFE-17). Item by item, so a change can
     * check only the items it names. Runs during the base `init`, so it must not read a subclass field.
     */
    protected open fun stale(items: List<SavedItem>, now: Map<String, MediaItem>, full: Boolean): Set<String> =
        if (full) items.mapTo(HashSet()) { it.key } - now.keys else emptySet()

    /** Reads every item of the result again: on a new result, and when full access is granted. */
    private suspend fun prune() {
        val result = savedState.value?.value ?: return
        val epoch = media.epoch.value
        readEpoch = null
        val full = access.state.value.media == MediaAccess.Full
        if (!full && !checksWithoutFullAccess) return
        val items = itemsOf(result)
        val now = media.itemsForReconciliation(items.map { it.key }) ?: return
        readEpoch = epoch
        update(stale(items, now, full))
    }

    /**
     * A library [change]: checks only the result's items it names (AGENTS.md "Patch lists from LibraryChange IDs"). A
     * version or visibility change, or a missed change, can hide others, so those read everything.
     */
    private suspend fun changed(change: LibraryChange) {
        val result = savedState.value?.value ?: return
        val last = readEpoch
        if (last != null && change.epoch <= last) return
        if (last == null || change.versionChanged || change.visibilityChanged || change.epoch != last + 1) return prune()
        readEpoch = change.epoch
        val full = access.state.value.media == MediaAccess.Full
        val named = change.changedKeys + change.removedKeys
        val items = itemsOf(result).filter { it.key in named }
        if (items.isEmpty() || (!full && !checksWithoutFullAccess)) return
        val now = media.itemsForReconciliation(items.map { it.key })
        if (now == null) {
            readEpoch = null
            return
        }
        update(gone - items.mapTo(HashSet()) { it.key } + stale(items, now, full))
    }

    /** [stale] is what the last read found. */
    private fun update(stale: Set<String>) {
        if (stale == gone) return
        gone = stale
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

    /** The count the home badge shows. Runs during the base `init`, so it must not read a subclass field. */
    protected open fun liveCount(): Int = items.value.orEmpty().size

    /** A count from the live list: it survives the library change a delete causes (iOS `ScanResults.record`). */
    protected fun recordCount() = scans.recordCount(tool, liveCount())

    private companion object {
        const val RESULT_AT = "scan.resultAt"
    }
}
