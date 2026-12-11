package com.sakshammittal.tidybyte.feature.cleanup.duplicates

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
import com.sakshammittal.tidybyte.core.media.api.MediaQueries
import com.sakshammittal.tidybyte.core.media.api.MediaRepository
import com.sakshammittal.tidybyte.core.media.delete.CleanupDeleteFlow
import com.sakshammittal.tidybyte.feature.cleanup.common.CleanupDeleteState
import com.sakshammittal.tidybyte.feature.cleanup.common.GroupSort
import com.sakshammittal.tidybyte.feature.cleanup.common.GroupToolState
import com.sakshammittal.tidybyte.feature.cleanup.common.MediaGroup
import com.sakshammittal.tidybyte.feature.cleanup.common.Selection
import com.sakshammittal.tidybyte.feature.cleanup.common.deletable
import com.sakshammittal.tidybyte.feature.cleanup.common.extraCount
import com.sakshammittal.tidybyte.feature.cleanup.common.extras
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Duplicates (PRD §3.1, iOS `DuplicateFinderViewModel`). The scan runs in [scans], so it outlives the screen. A new
 * result marks every exact copy but the keeper, never a favorite (SAFE-05); visual groups start unmarked. Marks, keeper
 * picks, the scan type, the sort and the open group live in [handle] (SAFE-13). Deletes run in [appScope].
 */
class DuplicatesViewModel(
    private val handle: SavedStateHandle,
    private val scans: ScanRepository,
    private val media: MediaRepository,
    private val access: AccessRepository,
    deleteFlow: CleanupDeleteFlow,
    appScope: CoroutineScope,
    private val scanner: DuplicateScanner,
) : ViewModel() {
    val groupState = GroupToolState(handle)

    private var saved by mutableStateOf<Saved<DuplicateResult>?>(null)
    private var loaded by mutableStateOf(false)

    var scanType by mutableStateOf(handle.get<String>(TYPE)?.let(DuplicateScanType::valueOf) ?: DuplicateScanType.Exact)
        private set
    var sort by mutableStateOf(handle.get<String>(SORT)?.let(GroupSort::valueOf) ?: GroupSort.MostItems)
        private set

    /** The group the comparison pager shows; null = the list. */
    var openGroupId by mutableStateOf(handle.get<String>(OPEN))
        private set

    /** "New Scan" was tapped: the screen shows the idle state over the saved result. */
    var newScan by mutableStateOf(handle.get<Boolean>(NEW_SCAN) ?: false)
        private set

    private val exactGroups by derivedStateOf { groupState.live(saved?.value?.exact.orEmpty().map { it.group() }) }
    private val visualGroups by derivedStateOf { groupState.live(saved?.value?.visual.orEmpty().map { it.group() }) }

    /** Live groups, exact first before the sort. */
    val groups by derivedStateOf { sort.sort(exactGroups + visualGroups) }
    val exactIds by derivedStateOf { exactGroups.mapTo(HashSet()) { it.id } }

    /** What the delete bar counts and sends: marked members, never a keeper (SAFE-06). */
    val selected: List<MediaItem> by derivedStateOf { groupState.selection.deletable(groups) }

    val skipped: Int get() = saved?.value?.skipped ?: 0

    /** For `rememberToolPhase`: nothing until the saved result is read, then the live group count or null. */
    val groupCount: Flow<Int?> = snapshotFlow { loaded to saved?.let { groups.size } }.filter { it.first }.map { it.second }

    val delete = CleanupDeleteState(
        deleteFlow,
        TOOL,
        appScope,
        onDeleted = { outcome ->
            appScope.launch(Dispatchers.Main) {
                groupState.deleted(outcome)
                // A pager whose group the delete emptied closes, so a Restore does not open it again.
                if (groups.none { it.id == openGroupId }) open(null)
                // A count from the live list: it survives the library change this delete causes (iOS `ScanResults.record`).
                scans.recordCount(TOOL, groups.extraCount())
            }
        },
        onRestored = { result ->
            appScope.launch(Dispatchers.Main) {
                groupState.restored(result)
                scans.recordCount(TOOL, groups.extraCount())
            }
        },
    )

    init {
        viewModelScope.launch {
            scans.result(TOOL, STAMP, DuplicateResult.serializer()).collect { result ->
                if (result != null) {
                    groupState.adopt(result.savedAt, result.value.items(), media, access) {
                        Selection.suggested(groupState.live(result.value.exact.map { it.group() }))
                    }
                }
                saved = result
                loaded = true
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
        groupState.prune(result.items(), media, access)
    }

    private fun DuplicateResult.items() = (exact + visual).flatMap { it.items }

    fun chooseType(type: DuplicateScanType) {
        scanType = type
        handle[TYPE] = type.name
    }

    fun chooseSort(value: GroupSort) {
        sort = value
        handle[SORT] = value.name
    }

    fun open(group: MediaGroup?) {
        openGroupId = group?.id
        handle[OPEN] = group?.id
    }

    fun showNewScan() {
        newScan = true
        handle[NEW_SCAN] = true
    }

    fun scan() {
        newScan = false
        handle[NEW_SCAN] = false
        open(null)
        val type = scanType
        val media = media
        val scanner = scanner
        scans.start(TOOL, STAMP, DuplicateResult.serializer(), DuplicateCheckpoint.serializer()) {
            scanner.scan(this, type, media.query(MediaQueries.all)).also { result ->
                recordCount((result.exact + result.visual).extraCount())
            }
        }
    }

    /** Stops the scan; its checkpoint stays, so the next scan of the same library resumes. */
    fun cancel() = scans.cancel(TOOL)

    fun toggle(group: MediaGroup, item: MediaItem) = groupState.select(groupState.selection.toggle(item.key, group))

    fun toggleGroup(group: MediaGroup) = groupState.select(groupState.selection.toggleGroup(group))

    /** Select All marks every member but the keepers, favorites too: an explicit tap (iOS `selectAllForDeletion`). */
    fun selectAll() = groupState.select(Selection(groups.flatMap { group -> group.extras().map { it.key } }.toSet()))

    fun deselectAll() = groupState.select(Selection())

    val allSelected: Boolean get() = groups.isNotEmpty() && groups.all { groupState.selection.isGroupMarked(it) }

    fun deleteSelected() = delete.request(selected)

    /** Every member of [group] but the keeper (SAFE-06). */
    fun deleteGroup(group: MediaGroup) = delete.request(group.extras())

    companion object {
        val TOOL = CleanupTool.Duplicates

        /** One result per tool: the scan type is inside the result. Bump when the result changes meaning. */
        const val STAMP = "v1"
        private const val TYPE = "duplicates.type"
        private const val SORT = "duplicates.sort"
        private const val OPEN = "duplicates.open"
        private const val NEW_SCAN = "duplicates.newScan"
    }
}
