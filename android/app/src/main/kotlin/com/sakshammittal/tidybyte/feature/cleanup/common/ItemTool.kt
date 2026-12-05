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
import com.sakshammittal.tidybyte.core.media.api.MediaItem
import com.sakshammittal.tidybyte.core.media.api.MediaRepository
import com.sakshammittal.tidybyte.core.media.delete.CleanupDeleteFlow
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * The ViewModel of a tool that lists single items from a library query (Screenshots, Screen Recordings, Large Files).
 * It runs [query] again on each library change and on [reload], keeps the marks and the sort in [handle] (SAFE-13),
 * and owns the tool's [delete], whose work runs in `appScope`. Marks of items that left the library are dropped; marks
 * hidden by a filter stay, and only [visible] marks reach Delete and Share.
 */
abstract class ItemToolViewModel(
    private val handle: SavedStateHandle,
    media: MediaRepository,
    flow: CleanupDeleteFlow,
    tool: CleanupTool,
    appScope: CoroutineScope,
    defaultSort: ItemSort,
    private val query: suspend MediaRepository.() -> List<MediaItem>,
) : ViewModel() {
    private val found = MutableStateFlow<List<MediaItem>?>(null)

    /** The query result; null until the first query ends. */
    val items: StateFlow<List<MediaItem>?> = found.asStateFlow()

    private val failure = MutableStateFlow<Throwable?>(null)
    val error: StateFlow<Throwable?> = failure.asStateFlow()

    private val marks = MutableStateFlow(readMarks())
    val selection: StateFlow<Selection> = marks.asStateFlow()

    val sort: StateFlow<ItemSort> = handle.getStateFlow(SORT, defaultSort)

    /** The rows on screen, in order; null until the first query ends. */
    abstract val visible: StateFlow<List<MediaItem>?>

    val delete = CleanupDeleteState(flow, tool, appScope, onDeleted = { outcome ->
        // onDeleted runs in appScope; the list and the saved marks change on the main thread.
        viewModelScope.launch { remove(outcome.credited.mapTo(HashSet()) { it.key } + outcome.dropped) }
    })

    private val reloads = MutableStateFlow(0)

    init {
        viewModelScope.launch {
            combine(media.epoch, reloads) { epoch, reload -> epoch to reload }.collectLatest {
                try {
                    val result = media.query()
                    found.value = result
                    failure.value = null
                    val keys = result.mapTo(HashSet()) { it.key }
                    setMarks(Selection(marks.value.keys.filterTo(HashSet()) { it in keys }))
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.e(TAG, "Query of ${tool.key} failed", e)
                    failure.value = e
                }
            }
        }
    }

    /** Try Again and Scan Again: the query runs again. */
    fun reload() {
        reloads.value++
    }

    fun setSort(sort: ItemSort) {
        handle[SORT] = sort
    }

    fun toggle(item: MediaItem) = setMarks(marks.value.toggle(item.key))

    fun selectAll(items: List<MediaItem>) = setMarks(marks.value.selectAll(items.map { it.key }))

    fun deselectAll(items: List<MediaItem>) = setMarks(marks.value.deselectAll(items.map { it.key }))

    /** [items] sorted by [sort]; for [visible]. */
    protected fun sorted(items: List<MediaItem>?, sort: ItemSort): List<MediaItem>? = items?.let { sort.sort(it) }

    private fun remove(keys: Set<String>) {
        found.value = found.value?.filterNot { it.key in keys }
        setMarks(marks.value.without(keys))
    }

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
        const val TAG = "ItemTool"
        const val SORT = "sort"
        const val MARKS = "marks"
    }
}

/**
 * The screen of an [ItemToolViewModel] tool on [CleanupToolScreen]: the phase from the query, the delete bar on the
 * visible marks, and the confirm dialog and snackbar. [actions] and [results] get the visible marked rows; [results]
 * gets the visible rows too.
 */
@Composable
fun ItemToolScreen(
    model: ItemToolViewModel,
    tool: CleanupTool,
    explainer: String,
    emptyBody: String,
    onBack: () -> Unit,
    partialAccess: Boolean,
    onSelectMore: () -> Unit,
    onReviewInSwipe: (() -> Unit)? = null,
    actions: @Composable RowScope.(selected: List<MediaItem>) -> Unit = {},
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
        // A query, not a scan: no Scanning phase, and Scan Again queries again.
        phase = ToolPhase.of(progress = null, error = error, counted = visible != null, resultCount = items?.size),
        selected = selected,
        onDelete = { model.delete.request(selected) },
        snackbar = snackbar,
        onScan = model::reload,
        onCancel = {},
        onBack = onBack,
        partialAccess = partialAccess,
        onSelectMore = onSelectMore,
        onReviewInSwipe = onReviewInSwipe,
        actions = { actions(selected) },
    ) { results(shown, selected) }
}
