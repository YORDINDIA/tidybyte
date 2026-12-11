package com.sakshammittal.tidybyte.feature.cleanup.similar

import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.sakshammittal.tidybyte.core.analysis.image.ImageQuality
import com.sakshammittal.tidybyte.core.data.api.Saved
import com.sakshammittal.tidybyte.core.data.api.ScanRepository
import com.sakshammittal.tidybyte.core.data.prefs.PrefKeys
import com.sakshammittal.tidybyte.core.data.prefs.Preferences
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
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Similar Photos (PRD §3.1, iOS `SimilarPhotosViewModel`). The scan runs in [scans], so it outlives the screen. A new
 * result starts with no marks; Select All applies the suggested selection: every member but the keeper, never a
 * favorite (SAFE-05, SAFE-06). Marks, keeper picks, the sort, the open group and New Scan live in [handle] (SAFE-13).
 * The time window is the `similarPhotoTimeWindow` setting. Deletes run in [appScope].
 */
class SimilarViewModel(
    private val handle: SavedStateHandle,
    private val scans: ScanRepository,
    private val media: MediaRepository,
    private val access: AccessRepository,
    deleteFlow: CleanupDeleteFlow,
    appScope: CoroutineScope,
    private val preferences: Preferences,
    private val scanner: SimilarScanner,
) : ViewModel() {
    val groupState = GroupToolState(handle)

    private var saved by mutableStateOf<Saved<SimilarResult>?>(null)
    private var loaded by mutableStateOf(false)

    /** The time window setting in seconds. The slider changes it at once; the next scan uses it. */
    var windowSeconds by mutableDoubleStateOf(DEFAULT_WINDOW)
        private set

    var sort by mutableStateOf(handle.get<String>(SORT)?.let(GroupSort::valueOf) ?: GroupSort.Oldest)
        private set

    /** The group the comparison pager shows; null = the list. */
    var openGroupId by mutableStateOf(handle.get<String>(OPEN))
        private set

    /** "New Scan" was tapped: the screen shows the idle state over the saved result. */
    var newScan by mutableStateOf(handle.get<Boolean>(NEW_SCAN) ?: false)
        private set

    private val scanned by derivedStateOf { saved?.value?.groups.orEmpty().associateBy { it.group.id } }

    /**
     * The live groups and why each keeper won. A pick is Your Choice; a keeper that left the library is picked again by
     * the score, as iOS `applyDeletion` does.
     */
    private val live by derivedStateOf {
        groupState.live(saved?.value?.groups.orEmpty().map { it.group.group() }).map { group ->
            val scan = scanned.getValue(group.id)
            when (group.keeperKey) {
                in groupState.picks -> group to BestReason.YourChoice
                scan.group.keeperKey -> group to scan.reason
                else -> selectBest(group.items, scan.quality).let { (best, reason) -> group.copy(keeperKey = best.key) to reason }
            }
        }
    }

    val groups by derivedStateOf { sort.sort(live.map { it.first }) }
    private val reasons by derivedStateOf { live.associate { (group, reason) -> group.id to reason } }
    private val quality by derivedStateOf { saved?.value?.groups.orEmpty().flatMap { it.quality.entries }.associate { it.key to it.value } }

    /** What the delete bar counts and sends: marked members, never a keeper (SAFE-06). */
    val selected: List<MediaItem> by derivedStateOf { groupState.selection.deletable(groups) }

    /** Every member but the keepers, never a favorite (SAFE-05). */
    private val suggested by derivedStateOf { Selection.suggested(groups) }

    /** False when every extra is a favorite: Select All would mark nothing. */
    val hasSuggestions: Boolean get() = suggested.keys.isNotEmpty()

    val allSuggestedSelected: Boolean get() = hasSuggestions && groupState.selection.keys.containsAll(suggested.keys)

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
            scans.result(TOOL, STAMP, SimilarResult.serializer()).collect { result ->
                // A fresh scan starts with no marks (iOS `selectionAfterScan`).
                if (result != null) groupState.adopt(result.savedAt, result.value.items(), media, access) { Selection() }
                saved = result
                loaded = true
            }
        }
        viewModelScope.launch { media.changes.collect { prune() } }
        viewModelScope.launch {
            // A grant of full access makes "gone" knowable again.
            access.state.collect { if (it.media == MediaAccess.Full) prune() }
        }
        // shortcut: an older settings emission can land just after setWindow and hold the old window for a few ms; count
        // the writes in flight and skip emissions until they end if a scan ever starts with a stale window.
        viewModelScope.launch {
            preferences.settings.map { it.similarPhotoTimeWindow }.distinctUntilChanged().collect { windowSeconds = it.coerceIn(MIN_WINDOW, MAX_WINDOW) }
        }
    }

    private suspend fun prune() {
        val result = saved?.value ?: return
        groupState.prune(result.items(), media, access)
    }

    private fun SimilarResult.items() = groups.flatMap { it.group.items }

    /** Why [group]'s keeper won. */
    fun reason(group: MediaGroup): BestReason = reasons[group.id] ?: BestReason.BestOverall

    /** The sharpness and exposure the scan measured, for the pager's bars. */
    fun quality(item: MediaItem): ImageQuality? = quality[item.key]?.imageQuality()

    /** The slider moved; the setting is written now, so Settings shows the same window. */
    fun setWindow(seconds: Double) {
        windowSeconds = seconds.coerceIn(MIN_WINDOW, MAX_WINDOW)
        val value = windowSeconds
        viewModelScope.launch { preferences.set(PrefKeys.similarPhotoTimeWindow, value) }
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
        val window = windowSeconds
        val media = media
        val scanner = scanner
        scans.start(TOOL, STAMP, SimilarResult.serializer(), SimilarCheckpoint.serializer()) {
            scanner.scan(this, window, media.query(MediaQueries.photos)).also { result ->
                recordCount(result.groups.sumOf { it.group.items.size - 1 })
            }
        }
    }

    /** Stops the scan; its checkpoint stays, so the next scan of the same library and window resumes. */
    fun cancel() = scans.cancel(TOOL)

    fun toggle(group: MediaGroup, item: MediaItem) = groupState.select(groupState.selection.toggle(item.key, group))

    /** The group's Select marks every member but the keeper, favorites too: an explicit tap. */
    fun toggleGroup(group: MediaGroup) = groupState.select(groupState.selection.toggleGroup(group))

    /** Select All applies the suggested selection (iOS `selectSuggested`). */
    fun selectSuggested() = groupState.select(Selection(groupState.selection.keys + suggested.keys))

    fun deselectAll() = groupState.select(Selection())

    fun deleteSelected() = delete.request(selected)

    /** Every member of [group] but the keeper (SAFE-06). */
    fun deleteGroup(group: MediaGroup) = delete.request(group.extras())

    companion object {
        val TOOL = CleanupTool.Similar

        /** One result per tool: the window is inside the result. Bump when the result changes meaning. */
        const val STAMP = "v1"
        const val DEFAULT_WINDOW = 5.0
        const val MIN_WINDOW = 1.0
        const val MAX_WINDOW = 60.0
        private const val SORT = "similar.sort"
        private const val OPEN = "similar.open"
        private const val NEW_SCAN = "similar.newScan"
    }
}
