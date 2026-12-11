package com.sakshammittal.tidybyte.feature.cleanup.bursts

import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.sakshammittal.tidybyte.R
import com.sakshammittal.tidybyte.core.data.api.Saved
import com.sakshammittal.tidybyte.core.data.api.ScanRepository
import com.sakshammittal.tidybyte.core.media.api.AccessRepository
import com.sakshammittal.tidybyte.core.media.api.CleanupTool
import com.sakshammittal.tidybyte.core.media.api.MediaAccess
import com.sakshammittal.tidybyte.core.media.api.MediaItem
import com.sakshammittal.tidybyte.core.media.api.MediaQueries
import com.sakshammittal.tidybyte.core.media.api.MediaRepository
import com.sakshammittal.tidybyte.core.media.delete.CleanupDeleteFlow
import com.sakshammittal.tidybyte.core.media.delete.DeleteOutcome
import com.sakshammittal.tidybyte.feature.cleanup.common.CleanupDeleteState
import com.sakshammittal.tidybyte.feature.cleanup.common.GroupSort
import com.sakshammittal.tidybyte.feature.cleanup.common.GroupToolState
import com.sakshammittal.tidybyte.feature.cleanup.common.MediaGroup
import com.sakshammittal.tidybyte.feature.cleanup.common.Selection
import com.sakshammittal.tidybyte.feature.cleanup.common.deletable
import com.sakshammittal.tidybyte.feature.cleanup.common.extraCount
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.serialization.builtins.serializer

/**
 * What Auto-Clean sends (iOS `autoCleanArmedIds`): an untouched group's suggestion, and a touched group's marks only, so
 * a frame the user kept is never sent. Never a keeper (SAFE-06); a favorite only when the user marked it (SAFE-05).
 */
internal fun autoCleanItems(groups: List<MediaGroup>, touched: Set<String>, selection: Selection): List<MediaItem> =
    groups.flatMap { group ->
        group.items.filter { item ->
            item.key != group.keeperKey &&
                if (group.id in touched) item.key in selection else !item.isFavorite
        }
    }

/**
 * The marks after a rescan (iOS `mergedSelection`): the old marks that still exist, plus the suggestion of every group
 * the user never touched, minus the keepers.
 */
internal fun mergedSelection(old: Selection, groups: List<MediaGroup>, touched: Set<String>): Selection {
    val survivors = groups.flatMapTo(HashSet()) { it.keys }
    val suggested = Selection.suggested(groups.filter { it.id !in touched }).keys
    return Selection((old.keys.filterTo(HashSet()) { it in survivors } + suggested) - groups.map { it.keeperKey }.toSet())
}

/** Why the keeper is the keeper (iOS `keeperReason`). */
internal fun keeperReason(group: MediaGroup, covers: Set<String>, picks: Set<String>): Int {
    val keeper = group.keeper ?: return R.string.kept_auto_pick
    val others = group.items.filter { it.key != keeper.key }
    return when {
        keeper.key in picks -> R.string.kept_your_choice
        keeper.key in covers -> R.string.platform_kept_iphone_s_pick
        keeper.isFavorite -> R.string.kept_favorite
        others.all { it.width.toLong() * it.height < keeper.width.toLong() * keeper.height } -> R.string.kept_highest_resolution
        others.all { it.dateMs < keeper.dateMs } -> R.string.kept_last_frame
        else -> R.string.kept_auto_pick
    }
}

/**
 * Bursts (PRD §3.1, iOS `BurstCleanerViewModel`). A result marks every frame but the keeper, never a favorite (SAFE-05).
 * A group the user changes is "touched": Auto-Clean and a rescan keep its marks as they are. Marks, picks and touched
 * groups live in [handle] (SAFE-13). Deletes run in [appScope].
 */
class BurstsViewModel(
    private val handle: SavedStateHandle,
    private val scans: ScanRepository,
    private val media: MediaRepository,
    private val access: AccessRepository,
    deleteFlow: CleanupDeleteFlow,
    appScope: CoroutineScope,
    private val scanner: BurstScanner,
) : ViewModel() {
    val groupState = GroupToolState(handle)

    private var saved by mutableStateOf<Saved<BurstResult>?>(null)
    private var loaded by mutableStateOf(false)

    var touched by mutableStateOf(handle.get<ArrayList<String>>(TOUCHED).orEmpty().toSet())
        private set
    var sort by mutableStateOf(handle.get<String>(SORT)?.let(GroupSort::valueOf) ?: GroupSort.MostItems)
        private set
    var openGroupId by mutableStateOf(handle.get<String>(OPEN))
        private set

    /** Bursts the last delete cleaned down to one photo; 0 = no notice. */
    var collapsed by mutableIntStateOf(0)
        private set

    val covers by derivedStateOf { saved?.value?.covers.orEmpty().toSet() }
    private val pick by derivedStateOf { burstPick(covers) }
    val groups by derivedStateOf { sort.sort(groupState.live(saved?.value?.groups.orEmpty().map { it.group() }, pick)) }
    val selected: List<MediaItem> by derivedStateOf { groupState.selection.deletable(groups) }
    val autoClean: List<MediaItem> by derivedStateOf { autoCleanItems(groups, touched, groupState.selection) }

    val groupCount: Flow<Int?> = snapshotFlow { loaded to saved?.let { groups.size } }.filter { it.first }.map { it.second }

    val delete = CleanupDeleteState(
        deleteFlow,
        TOOL,
        appScope,
        onDeleted = { outcome -> appScope.launch(Dispatchers.Main) { applyDeleted(outcome) } },
        onRestored = { result ->
            appScope.launch(Dispatchers.Main) {
                // Restore brings the frames back: the bursts are no longer down to one photo.
                collapsed = 0
                groupState.restored(result)
                scans.recordCount(TOOL, groups.extraCount())
            }
        },
        // Cleared at the tap, not when the restore ends: the notice must not show while the frames come back.
        onRestore = ::dismissNotice,
    )

    init {
        viewModelScope.launch {
            scans.result(TOOL, STAMP, BurstResult.serializer()).collect { result ->
                if (result != null) {
                    val ids = result.value.groups.mapTo(HashSet()) { it.id }
                    groupState.adopt(result.savedAt, result.value.items(), media, access) { old ->
                        // Groups the rescan found again keep the user's choices; new groups get the suggestion.
                        markTouched(touched intersect ids)
                        mergedSelection(old, groupState.live(result.value.groups.map { it.group() }, burstPick(result.value.covers.toSet())), touched)
                    }
                }
                saved = result
                loaded = true
            }
        }
        viewModelScope.launch { media.changes.collect { prune() } }
        viewModelScope.launch { access.state.collect { if (it.media == MediaAccess.Full) prune() } }
    }

    private suspend fun prune() {
        val result = saved?.value ?: return
        groupState.prune(result.items(), media, access)
    }

    private fun BurstResult.items() = groups.flatMap { it.items }

    private fun applyDeleted(outcome: DeleteOutcome) {
        val removed = outcome.credited.map { it.key }.toSet() + outcome.dropped
        // Counted before the groups change: a burst left with one frame drops out of the list (iOS `collapseNotice`).
        val cleaned = groups.count { group -> group.items.count { it.key !in removed } == 1 }
        groupState.deleted(outcome)
        if (cleaned > 0) collapsed = cleaned
        // A pager whose burst the delete emptied closes, so a Restore does not open it again.
        if (groups.none { it.id == openGroupId }) open(null)
        scans.recordCount(TOOL, groups.extraCount())
    }

    private fun markTouched(value: Set<String>) {
        touched = value
        handle[TOUCHED] = ArrayList(value)
    }

    private fun touch(group: MediaGroup) {
        if (group.id !in touched) markTouched(touched + group.id)
    }

    fun chooseSort(value: GroupSort) {
        sort = value
        handle[SORT] = value.name
    }

    fun open(group: MediaGroup?) {
        openGroupId = group?.id
        handle[OPEN] = group?.id
    }

    fun scan() {
        open(null)
        collapsed = 0
        val media = media
        val scanner = scanner
        scans.start(TOOL, STAMP, BurstResult.serializer(), Unit.serializer()) {
            scanner.scan(this, media.query(MediaQueries.photos)).also { result ->
                recordCount(result.groups.extraCount())
            }
        }
    }

    fun cancel() = scans.cancel(TOOL)

    fun toggle(group: MediaGroup, item: MediaItem) {
        touch(group)
        groupState.select(groupState.selection.toggle(item.key, group))
    }

    fun toggleGroup(group: MediaGroup) {
        touch(group)
        groupState.select(groupState.selection.toggleGroup(group))
    }

    /** From the pager: Delete or Keep on one frame. */
    fun select(group: MediaGroup, value: Selection) {
        touch(group)
        groupState.select(value)
    }

    fun setKeeper(group: MediaGroup, item: MediaItem) {
        touch(group)
        groupState.pick(group, item)
    }

    fun deleteSelected() = delete.request(selected)

    fun autoCleanAll() = delete.request(autoClean)

    fun dismissNotice() {
        collapsed = 0
    }

    companion object {
        val TOOL = CleanupTool.Bursts
        const val STAMP = "v1"
        private const val TOUCHED = "bursts.touched"
        private const val SORT = "bursts.sort"
        private const val OPEN = "bursts.open"
    }
}
