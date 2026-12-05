package com.sakshammittal.tidybyte.feature.cleanup.textphotos

import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.sakshammittal.tidybyte.core.data.api.Saved
import com.sakshammittal.tidybyte.core.data.api.ScanRepository
import com.sakshammittal.tidybyte.core.media.api.AccessRepository
import com.sakshammittal.tidybyte.core.media.api.CleanupTool
import com.sakshammittal.tidybyte.core.media.api.MediaAccess
import com.sakshammittal.tidybyte.core.media.api.MediaItem
import com.sakshammittal.tidybyte.core.media.api.MediaRepository
import com.sakshammittal.tidybyte.core.media.delete.CleanupDeleteFlow
import com.sakshammittal.tidybyte.feature.cleanup.common.CleanupDeleteState
import com.sakshammittal.tidybyte.feature.cleanup.common.GroupToolState
import com.sakshammittal.tidybyte.feature.cleanup.common.ItemSort
import com.sakshammittal.tidybyte.feature.cleanup.common.Selection
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Text Photos (PRD §3.2, iOS `TextPhotosViewModel`). The scan runs in [scans], so it outlives the screen. [age] narrows
 * the saved result without a new scan, against the scan's own time. Marks, the age and the sort live in [handle]
 * (SAFE-13); a mark that the age filter hides is dropped, so Delete and Review in Swipe get only visible rows.
 */
class TextPhotosViewModel(
    private val handle: SavedStateHandle,
    private val scans: ScanRepository,
    private val media: MediaRepository,
    private val access: AccessRepository,
    deleteFlow: CleanupDeleteFlow,
    appScope: CoroutineScope,
    private val scanner: TextPhotoScanner,
    private val clock: () -> Long = System::currentTimeMillis,
) : ViewModel() {
    // shortcut: marks are an ArrayList<String> in the handle (GroupToolState); move to ItemTool's LongArray per volume
    // if a result ever holds thousands of photos.
    val state = GroupToolState(handle)

    private var saved by mutableStateOf<Saved<TextPhotoResult>?>(null)
    private var loaded by mutableStateOf(false)

    /** Saved photos that are gone, edited, or now a favorite or a screenshot ([TextPhotoPolicy.isStale]). */
    private var stale by mutableStateOf(emptySet<String>())

    var age by mutableStateOf(handle.get<String>(AGE)?.let(TextPhotoAge::valueOf) ?: TextPhotoPolicy.defaultAge)
        private set
    var sort by mutableStateOf(handle.get<String>(SORT)?.let(ItemSort::valueOf) ?: TextPhotoPolicy.defaultSort)
        private set

    /** Every text photo of the saved result still in the library, all ages. */
    private val photos by derivedStateOf {
        val removed = stale + state.removed
        saved?.value?.photos.orEmpty().filter { it.key !in removed }.map { it.item() }
    }

    /** The rows on screen: [age] and [sort] applied. */
    val visible: List<MediaItem> by derivedStateOf {
        saved?.value?.let { TextPhotoPolicy.visible(photos, age, it.scannedAtMs, sort) }.orEmpty()
    }

    val selected: List<MediaItem> by derivedStateOf { visible.filter { it.key in state.selection } }

    val skipped: Int get() = saved?.value?.skipped ?: 0
    val failed: Int get() = saved?.value?.failed ?: 0

    /** For `rememberToolPhase`: every age counts, so an age with no match still shows the age control. */
    val photoCount: Flow<Int?> = snapshotFlow { loaded to saved?.let { photos.size } }.filter { it.first }.map { it.second }

    val delete = CleanupDeleteState(
        deleteFlow,
        TOOL,
        appScope,
        onDeleted = { outcome ->
            appScope.launch(Dispatchers.Main) {
                state.deleted(outcome)
                scans.recordCount(TOOL, visible.size)
            }
        },
        onRestored = { result -> appScope.launch(Dispatchers.Main) { state.restored(result) } },
    )

    init {
        viewModelScope.launch {
            scans.result(TOOL, STAMP, TextPhotoResult.serializer()).collect { result ->
                // A new result starts unmarked (iOS); the result the marks belong to keeps them.
                if (result != null) state.adopt(result.savedAt) { Selection() }
                saved = result
                loaded = true
                prune()
            }
        }
        viewModelScope.launch { media.changes.collect { prune() } }
        viewModelScope.launch {
            // A grant of full access makes "gone" knowable again.
            access.state.collect { if (it.media == MediaAccess.Full) prune() }
        }
    }

    private suspend fun prune() {
        val result = saved?.value ?: return
        val now = media.items(result.photos.map { it.key })
        val full = access.state.value.media == MediaAccess.Full
        stale = result.photos.filter { TextPhotoPolicy.isStale(it.item(), now[it.key], full) }.mapTo(HashSet()) { it.key }
    }

    fun chooseAge(value: TextPhotoAge) {
        age = value
        handle[AGE] = value.name
        // A mark the new age hides must not be deleted unseen (iOS `formIntersection`).
        val shown = visible.mapTo(HashSet()) { it.key }
        state.select(Selection(state.selection.keys.filterTo(HashSet()) { it in shown }))
        if (saved != null) scans.recordCount(TOOL, visible.size)
    }

    fun chooseSort(value: ItemSort) {
        sort = value
        handle[SORT] = value.name
    }

    fun scan() {
        val media = media
        val scanner = scanner
        val clock = clock
        val age = age
        scans.start(TOOL, STAMP, TextPhotoResult.serializer(), TextPhotoCheckpoint.serializer()) {
            // A resume keeps the first run's time, so the 2-week cutoff and the candidates stay the same.
            val scannedAt = resumeFrom?.scannedAtMs ?: clock()
            val candidates = media.query(TextPhotoPolicy.candidates(scannedAt))
            scanner.scan(this, scannedAt, candidates).also { result ->
                val shown = TextPhotoPolicy.visible(result.photos.map { it.item() }, age, scannedAt, ItemSort.Oldest)
                recordCount(shown.size)
            }
        }
    }

    /** Stops the scan; its checkpoint stays, so the next scan of the same candidates resumes. */
    fun cancel() = scans.cancel(TOOL)

    fun toggle(item: MediaItem) = state.select(state.selection.toggle(item.key))

    fun selectAll() = state.select(state.selection.selectAll(visible.map { it.key }))

    fun deselectAll() = state.select(state.selection.deselectAll(visible.map { it.key }))

    fun deleteSelected() = delete.request(selected)

    companion object {
        val TOOL = CleanupTool.TextPhotos

        /** One result: the age is a view filter, not a scan setting. Bump when the result changes meaning. */
        const val STAMP = "v1"
        private const val AGE = "textPhotos.age"
        private const val SORT = "textPhotos.sort"
    }
}
