package com.sakshammittal.tidybyte.feature.cleanup.common

import android.os.Bundle
import android.util.Log
import androidx.compose.foundation.layout.RowScope
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.sakshammittal.tidybyte.core.designsystem.iconRes
import com.sakshammittal.tidybyte.core.designsystem.titleRes
import com.sakshammittal.tidybyte.core.media.api.CleanupTool
import com.sakshammittal.tidybyte.core.media.api.LibraryChange
import com.sakshammittal.tidybyte.core.media.api.MediaAccess
import com.sakshammittal.tidybyte.core.media.api.MediaItem
import com.sakshammittal.tidybyte.core.media.api.MediaQuery
import com.sakshammittal.tidybyte.core.media.api.MediaRepository
import com.sakshammittal.tidybyte.core.media.api.ThumbnailLoader
import com.sakshammittal.tidybyte.core.media.delete.CleanupDeleteFlow
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.onSubscription
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * The ViewModel of a Cleanup tool that lists single items: the query tools (Screenshots, Screen Recordings, Large Files)
 * and the scan tools (Blurry). It keeps the marks and the sort in [handle] (SAFE-13) and owns the tool's [delete], whose
 * work runs in `appScope`. A subclass feeds the list with [publish]. Marks of items that left the list are dropped; marks
 * hidden by a filter stay, and only [visible] marks reach Delete and Share.
 */
abstract class ItemListViewModel(
    private val handle: SavedStateHandle,
    flow: CleanupDeleteFlow,
    tool: CleanupTool,
    appScope: CoroutineScope,
    defaultSort: ItemSort,
) : ViewModel() {
    private val found = MutableStateFlow<List<MediaItem>?>(null)

    /** Every item of the result, in no order; null while there is none. */
    val items: StateFlow<List<MediaItem>?> = found.asStateFlow()

    protected val failure = MutableStateFlow<Throwable?>(null)
    val error: StateFlow<Throwable?> = failure.asStateFlow()

    private val marks = MutableStateFlow(readMarks())
    val selection: StateFlow<Selection> = marks.asStateFlow()

    val sort: StateFlow<ItemSort> = handle.getStateFlow(SORT, defaultSort)

    /** The rows on screen, in order; null while there is no result. */
    abstract val visible: StateFlow<List<MediaItem>?>

    val delete = CleanupDeleteState(
        flow,
        tool,
        appScope,
        // Both callbacks run in appScope; the list and the saved marks change on the main thread.
        onDeleted = { outcome -> viewModelScope.launch { removed(outcome.credited.mapTo(HashSet()) { it.key } + outcome.dropped) } },
        onRestored = { result -> viewModelScope.launch { restored(result.affected) } },
    )

    /** Start Scan, Scan Again and Try Again. */
    abstract fun reload()

    fun setSort(sort: ItemSort) {
        handle[SORT] = sort
    }

    fun toggle(item: MediaItem) {
        if (!isKept(item.key)) setMarks(marks.value.toggle(item.key))
    }

    fun selectAll(items: List<MediaItem>) = setMarks(marks.value.selectAll(items.filterNot { isKept(it.key) }.map { it.key }))

    fun deselectAll(items: List<MediaItem>) = setMarks(marks.value.deselectAll(items.map { it.key }))

    /** [items] sorted by [sort]; for [visible]. */
    protected fun sorted(items: List<MediaItem>?, sort: ItemSort): List<MediaItem>? = items?.let { sort.sort(it) }

    /** Shows [result] (null = no result) and clears the error. Marks of items not in [result] go. */
    protected fun publish(result: List<MediaItem>?) {
        found.value = result
        failure.value = null
        val keys = result.orEmpty().mapTo(HashSet()) { it.key }
        setMarks(Selection(marks.value.keys.filterTo(HashSet()) { it in keys }))
    }

    /** A new result starts with no marks. */
    protected fun clearMarks() = setMarks(Selection())

    /** A delete removed [keys]: they leave the list and the marks. */
    protected open fun removed(keys: Set<String>) {
        found.value = found.value?.filterNot { it.key in keys }
        setMarks(marks.value.without(keys))
    }

    /** The snackbar's Restore put [keys] back. A query tool reads them again on the library change that follows. */
    protected open fun restored(keys: Set<String>) = Unit

    /** A row that stays listed as converted (ItemToolViewModel keepCompleted). It cannot be marked. */
    protected open fun isKept(key: String) = false

    // One LongArray of IDs per volume: 8 bytes a mark, so Select All on 25,000 items stays far under the Binder limit.
    private fun setMarks(selection: Selection) {
        marks.value = selection
        val byVolume = selection.keys.groupBy({ it.substringBeforeLast(':') }, { it.substringAfterLast(':').toLong() })
        handle[MARKS] = Bundle().apply { byVolume.forEach { (volume, ids) -> putLongArray(volume, ids.toLongArray()) } }
    }

    private fun readMarks(): Selection {
        val saved = handle.get<Bundle>(MARKS) ?: return Selection()
        return Selection(saved.keySet().flatMapTo(HashSet()) { volume -> saved.getLongArray(volume)!!.map { "$volume:$it" } })
    }

    private companion object {
        const val SORT = "sort"
        const val MARKS = "marks"
    }
}

/**
 * A query tool: load the list once, then patch the changed MediaStore keys while access and IDs are stable.
 * [filter] must be itemwise; globally changing inputs reload or are returned by [excludedKeys].
 */
abstract class ItemToolViewModel(
    handle: SavedStateHandle,
    private val media: MediaRepository,
    flow: CleanupDeleteFlow,
    private val tool: CleanupTool,
    appScope: CoroutineScope,
    defaultSort: ItemSort,
    private val query: MediaQuery,
    /** Off for every tool but Motion Photos: [complete] keeps a converted row listed, with its item, until [reload]. */
    private val keepCompleted: Boolean = false,
    private val excludedKeys: suspend () -> Set<String> = { emptySet() },
    private val filter: suspend (List<MediaItem>) -> List<MediaItem> = { it },
) : ItemListViewModel(handle, flow, tool, appScope, defaultSort) {
    private val reloads = MutableStateFlow(0)

    // keepCompleted only. Declared before init: the query can publish during construction.
    private val listedByKey = HashMap<String, MediaItem>()
    private val completedKeys = HashSet<String>()

    private val candidates = LinkedHashMap<String, MediaItem>()
    private val removedDuringRead = HashSet<String>()
    private var excluded = emptySet<String>()
    private var loadedEpoch: Int? = null
    private var loadedAccess: MediaAccess? = null

    init {
        viewModelScope.launch {
            // Subscribe to the non-replaying change feed before taking the initial snapshot.
            val subscribed = media.changes.onSubscription { emit(INITIAL_CHANGE) }.map {
                if (it === INITIAL_CHANGE) Refresh.Reload else Refresh.Delta(it)
            }
            val permissions = media.accessState
                ?.map { it.media }
                ?.distinctUntilChanged()
                ?.map { Refresh.Scope }
                ?: emptyFlow()
            merge(subscribed, reloads.drop(1).map { Refresh.Reload }, permissions).collect { refresh ->
                try {
                    removedDuringRead.clear()
                    val access = media.accessState?.value?.media
                    val change = (refresh as? Refresh.Delta)?.value
                    val last = loadedEpoch
                    val scopeChanged = last != null && access != loadedAccess
                    if (refresh == Refresh.Scope && !scopeChanged) return@collect
                    val identityChanged = change?.versionChanged == true || change?.visibilityChanged == true
                    if (!identityChanged && !scopeChanged && change != null && last != null && change.epoch <= last) return@collect
                    val gap = change != null && last != null && change.epoch != last + 1
                    val invalidate = scopeChanged || gap || identityChanged
                    if (invalidate) {
                        // Permission/identity edges: never leave old rows actionable during the replacement read.
                        completedKeys.clear()
                        listedByKey.clear()
                        candidates.clear()
                        publish(null)
                    }
                    if (change == null || last == null || invalidate || access != MediaAccess.Full) {
                        load(access)
                    } else {
                        patch(change, access)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    loadedEpoch = null
                    Log.e(TAG, "Query of ${tool.key} failed", e)
                    failure.value = e
                }
            }
        }
    }

    private suspend fun load(access: MediaAccess?) {
        val epoch = media.epoch.value
        val rows = if (access == MediaAccess.None) emptyList() else media.query(query)
        val nextExcluded = if (access == MediaAccess.None) emptySet() else excludedKeys()
        val result = filter(rows).filter { it.key !in nextExcluded }
        // A permission transition may have cancelled this snapshot while the next signal was queued.
        if (access != media.accessState?.value?.media) {
            reloads.value++
            return
        }
        candidates.clear()
        result.filterNot { it.key in removedDuringRead }.associateByTo(candidates) { it.key }
        excluded = nextExcluded
        loadedEpoch = epoch
        loadedAccess = access
        publish(listed(candidates.values.toList()))
    }

    private suspend fun patch(change: LibraryChange, access: MediaAccess) {
        val nextExcluded = excludedKeys()
        // A saved copy can hide or restore its original without that original changing in MediaStore.
        val read = (change.changedKeys + (excluded - nextExcluded)) - change.removedKeys - nextExcluded
        val reread = if (read.isEmpty()) emptyList() else filter(media.items(read).values.filter(query::matches))
        if (access != media.accessState?.value?.media) {
            reloads.value++
            return
        }
        var changed = false
        val updates = reread.filterNot { it.key in removedDuringRead }.associateBy { it.key }
        for (key in change.removedKeys + read + (nextExcluded - excluded)) {
            val replacement = updates[key]
            if (replacement == null) {
                changed = (candidates.remove(key) != null) || changed
            } else {
                changed = (candidates.put(key, replacement) != replacement) || changed
            }
        }
        excluded = nextExcluded
        loadedEpoch = change.epoch
        if (changed) publish(listed(candidates.values.toList()))
    }

    /** An explicit reload is a fresh load: the converted rows leave the list. */
    override fun reload() {
        completedKeys.clear()
        listedByKey.clear()
        reloads.value++
    }

    override fun removed(keys: Set<String>) {
        removedDuringRead += keys
        keys.forEach { candidates.remove(it) }
        super.removed(keys)
    }

    private sealed interface Refresh {
        data class Delta(val value: LibraryChange) : Refresh
        data object Reload : Refresh
        data object Scope : Refresh
    }

    override fun isKept(key: String) = key in completedKeys

    /**
     * The converted rows [keys] stay listed with their items, and cannot be marked, until [reload]. A key whose item has
     * not been listed is ignored. Off unless keepCompleted.
     */
    protected fun complete(keys: Collection<String>) {
        if (!keepCompleted) return
        val added = keys.filter { it in listedByKey && completedKeys.add(it) }
        if (added.isEmpty()) return
        deselectAll(added.map { listedByKey.getValue(it) })
        items.value?.let { publish(listed(it)) }
    }

    /** [result] plus the converted rows that the query no longer returns. Caches every listed item when keepCompleted. */
    private fun listed(result: List<MediaItem>): List<MediaItem> {
        if (!keepCompleted) return result
        result.forEach { listedByKey[it.key] = it }
        val keys = result.mapTo(HashSet()) { it.key }
        return result + completedKeys.filter { it !in keys }.mapNotNull { listedByKey[it] }
    }

    private companion object {
        const val TAG = "ItemTool"
        val INITIAL_CHANGE = LibraryChange(-1, emptySet(), emptySet(), versionChanged = false)
    }
}

/** A query tool that shows every item in the chosen sort: Screenshots, Screen Recordings and Video Compression. */
abstract class SortedItemToolViewModel(
    handle: SavedStateHandle,
    media: MediaRepository,
    flow: CleanupDeleteFlow,
    tool: CleanupTool,
    appScope: CoroutineScope,
    defaultSort: ItemSort,
    query: MediaQuery,
    excludedKeys: suspend () -> Set<String> = { emptySet() },
    filter: suspend (List<MediaItem>) -> List<MediaItem> = { it },
) : ItemToolViewModel(handle, media, flow, tool, appScope, defaultSort, query, excludedKeys = excludedKeys, filter = filter) {
    final override val visible: StateFlow<List<MediaItem>?> =
        combine(items, sort, ::sorted).stateIn(viewModelScope, SharingStarted.Eagerly, null)
}

/**
 * The screen of an [ItemListViewModel] tool on [CleanupToolScreen]: the phase, the delete bar on the visible marks, and
 * the confirm dialog and snackbar. [phase] null is the phase of a query tool; a scan tool passes its scan phase, with
 * [onCancel], [skipped] and [idleOptions]. [actions] and [results] get the visible marked rows; [results] gets the
 * visible rows too. [bottomBar] replaces the delete bar.
 */
@Composable
fun ItemToolScreen(
    model: ItemListViewModel,
    tool: CleanupTool,
    explainer: String,
    emptyBody: String,
    onBack: () -> Unit,
    partialAccess: Boolean,
    onSelectMore: () -> Unit,
    onReviewInSwipe: (() -> Unit)? = null,
    phase: ToolPhase? = null,
    onCancel: () -> Unit = {},
    skipped: Int = 0,
    idleOptions: (@Composable () -> Unit)? = null,
    actions: @Composable RowScope.(selected: List<MediaItem>) -> Unit = {},
    alwaysActions: @Composable RowScope.() -> Unit = {},
    bottomBar: (@Composable (selected: List<MediaItem>) -> Unit)? = null,
    results: @Composable (visible: List<MediaItem>, selected: List<MediaItem>) -> Unit,
) {
    val items by model.items.collectAsStateWithLifecycle()
    val error by model.error.collectAsStateWithLifecycle()
    val visible by model.visible.collectAsStateWithLifecycle()
    val selection by model.selection.collectAsStateWithLifecycle()
    val shown = visible.orEmpty()
    val selected = remember(shown, selection) { shown.filter { it.key in selection } }
    val snackbar = remember { SnackbarHostState() }
    CleanupDeleteEffects(model.delete, snackbar)
    CleanupToolScreen(
        title = stringResource(tool.titleRes),
        icon = tool.iconRes,
        explainer = explainer,
        emptyBody = emptyBody,
        // A query has no Scanning phase, and Scan Again queries again.
        phase = phase ?: ToolPhase.of(progress = null, error = error, counted = visible != null, resultCount = items?.size),
        selected = selected,
        onDelete = { model.delete.request(selected) },
        snackbar = snackbar,
        onScan = model::reload,
        onCancel = onCancel,
        onBack = onBack,
        partialAccess = partialAccess,
        onSelectMore = onSelectMore,
        onReviewInSwipe = onReviewInSwipe,
        skipped = skipped,
        idleOptions = idleOptions,
        actions = { actions(selected) },
        alwaysActions = alwaysActions,
        bottomBar = bottomBar?.let { bar -> { bar(selected) } },
    ) { results(shown, selected) }
}

/**
 * A query tool on a grid (Screenshots, Screen Recordings): [ItemToolScreen] with [sorts] in its sort menu, and an
 * [ItemGrid] of the visible rows under [summary].
 */
@Composable
fun QueryGridTool(
    model: ItemListViewModel,
    tool: CleanupTool,
    sorts: List<ItemSort>,
    explainer: String,
    emptyBody: String,
    summary: @Composable (visible: List<MediaItem>) -> String,
    thumbnails: ThumbnailLoader,
    onBack: () -> Unit,
    partialAccess: Boolean,
    onSelectMore: () -> Unit,
    onReviewInSwipe: (() -> Unit)? = null,
) {
    val sort by model.sort.collectAsStateWithLifecycle()
    val selection by model.selection.collectAsStateWithLifecycle()
    ItemToolScreen(
        model = model,
        tool = tool,
        explainer = explainer,
        emptyBody = emptyBody,
        onBack = onBack,
        partialAccess = partialAccess,
        onSelectMore = onSelectMore,
        onReviewInSwipe = onReviewInSwipe,
        actions = { _ -> SortMenu(sort, sorts, { it.label }, model::setSort) },
    ) { visible, _ ->
        ItemGrid(
            summary = summary(visible),
            items = visible,
            loader = thumbnails,
            selection = selection,
            onToggle = model::toggle,
            onSelectAll = { model.selectAll(visible) },
            onDeselectAll = { model.deselectAll(visible) },
            onDelete = { model.delete.request(listOf(it)) },
        )
    }
}
