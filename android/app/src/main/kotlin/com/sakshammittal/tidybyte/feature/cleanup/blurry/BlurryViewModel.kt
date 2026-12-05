package com.sakshammittal.tidybyte.feature.cleanup.blurry

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import com.sakshammittal.tidybyte.core.data.api.Saved
import com.sakshammittal.tidybyte.core.data.api.ScanRepository
import com.sakshammittal.tidybyte.core.data.prefs.PrefKeys
import com.sakshammittal.tidybyte.core.data.prefs.Preferences
import com.sakshammittal.tidybyte.core.media.api.AccessRepository
import com.sakshammittal.tidybyte.core.media.api.BlurSensitivity
import com.sakshammittal.tidybyte.core.media.api.CleanupTool
import com.sakshammittal.tidybyte.core.media.api.MediaAccess
import com.sakshammittal.tidybyte.core.media.api.MediaItem
import com.sakshammittal.tidybyte.core.media.api.MediaQueries
import com.sakshammittal.tidybyte.core.media.api.MediaRepository
import com.sakshammittal.tidybyte.core.media.delete.CleanupDeleteFlow
import com.sakshammittal.tidybyte.feature.cleanup.common.ItemListViewModel
import com.sakshammittal.tidybyte.feature.cleanup.common.ItemSort
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * Blurry Photos (PRD §3.1, iOS `BlurryPhotosViewModel`). The scan runs in [scans], so it outlives the screen. The
 * result keeps the sensitivity it was scanned with; a different setting offers a rescan. One set of marks serves all
 * tabs; Delete sends the marks on the open tab. The tab, the sort, the marks and New Scan live in [handle] (SAFE-13).
 */
class BlurryViewModel(
    private val handle: SavedStateHandle,
    private val scans: ScanRepository,
    private val media: MediaRepository,
    private val access: AccessRepository,
    deleteFlow: CleanupDeleteFlow,
    appScope: CoroutineScope,
    private val preferences: Preferences,
    private val scanner: BlurryScanner,
) : ItemListViewModel(handle, deleteFlow, TOOL, appScope, ItemSort.Newest) {
    private val saved = MutableStateFlow<Saved<BlurryResult>?>(null)
    private val loaded = MutableStateFlow(false)

    /** Not in the library on the last check (full access only, SAFE-17). */
    private var gone = emptySet<String>()

    /** Trashed or dropped by this tool's delete, until a Restore. */
    // shortcut: kept in memory as in GroupToolState, so under partial access a new screen (or process death) shows the
    // trashed photos again until a rescan; save the deleted keys with the result if QA hits it.
    private var deleted = emptySet<String>()

    val tab: StateFlow<BlurryTab> = handle.getStateFlow(TAB, BlurryTab.Blurry)

    /** "New Scan" was tapped: the screen shows the idle state over the saved result. */
    val newScan: StateFlow<Boolean> = handle.getStateFlow(NEW_SCAN, false)

    private val sensitivityState = MutableStateFlow(BlurSensitivity.Medium)

    /** The blur sensitivity setting. The picker changes it at once; the next scan uses it. */
    val sensitivity: StateFlow<BlurSensitivity> = sensitivityState.asStateFlow()

    /** The sensitivity the result on screen was scanned with; null while there is none. */
    val scannedWith: StateFlow<BlurSensitivity?> = saved.map { it?.value?.sensitivity }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    /** Screenshots the scan left to the Screenshots tool. */
    val screenshots: StateFlow<Int> = saved.map { it?.value?.screenshots ?: 0 }.stateIn(viewModelScope, SharingStarted.Eagerly, 0)

    /** Photos that could not be decoded: the "N skipped" line. */
    val unreadable: StateFlow<Int> = saved.map { it?.value?.unreadable ?: 0 }.stateIn(viewModelScope, SharingStarted.Eagerly, 0)

    private val photos: StateFlow<Map<String, BlurryPhoto>> =
        saved.map { result -> result?.value?.photos.orEmpty().associateBy { it.item.key } }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyMap())

    /** The live photos on each tab. */
    val counts: StateFlow<Map<BlurryTab, Int>> = combine(items, photos, scannedWith) { items, photos, sensitivity ->
        if (items == null || sensitivity == null) return@combine emptyMap()
        items.flatMap { photos[it.key]?.tabs(sensitivity).orEmpty() }.groupingBy { it }.eachCount()
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyMap())

    override val visible: StateFlow<List<MediaItem>?> = combine(items, photos, scannedWith, tab, sort) { items, photos, sensitivity, tab, sort ->
        if (items == null || sensitivity == null) return@combine null
        sorted(items.filter { tab in photos[it.key]?.tabs(sensitivity).orEmpty() }, sort)
    }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    /** For `rememberToolPhase`: nothing until the saved result is read, then the live photo count or null. */
    val resultCount: Flow<Int?> = combine(loaded, items) { loaded, items -> loaded to items?.size }.filter { it.first }.map { it.second }

    init {
        viewModelScope.launch {
            scans.result(TOOL, STAMP, BlurryResult.serializer()).collect { result ->
                // A new result clears the removed keys and the marks; the result the marks belong to keeps them (SAFE-13).
                if (result != null && handle.get<Long>(RESULT_AT) != result.savedAt) {
                    handle[RESULT_AT] = result.savedAt
                    gone = emptySet()
                    deleted = emptySet()
                    clearMarks()
                }
                saved.value = result
                republish()
                loaded.value = true
                prune()
            }
        }
        viewModelScope.launch { media.changes.collect { prune() } }
        viewModelScope.launch {
            // A grant of full access makes "gone" knowable again.
            access.state.collect { if (it.media == MediaAccess.Full) prune() }
        }
        // shortcut: an older settings emission can land just after setSensitivity and hold the old value for a few
        // ms; count the writes in flight and skip emissions until they end if a scan ever starts with a stale value.
        viewModelScope.launch {
            preferences.settings.map { it.blurSensitivity }.distinctUntilChanged().collect { sensitivityState.value = it }
        }
    }

    /** The saved photos without the removed ones. */
    private fun republish() {
        publish(saved.value?.value?.photos?.filter { it.item.key !in deleted && it.item.key !in gone }?.map { it.item.item() })
    }

    /** Reads the result's keys again under full access; the ones not found left the library. */
    private suspend fun prune() {
        val result = saved.value?.value ?: return
        if (access.state.value.media != MediaAccess.Full) return
        val keys = result.photos.map { it.item.key }
        val missing = keys.toSet() - media.items(keys).keys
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
    private fun recordCount() = scans.recordCount(TOOL, items.value.orEmpty().size)

    /** The tile's bar on the open tab. */
    fun score(item: MediaItem): Float = photos.value[item.key]?.score(tab.value) ?: 0f

    fun setTab(value: BlurryTab) {
        handle[TAB] = value
    }

    /** The picker changed; the setting is written now, so Settings shows the same sensitivity. */
    fun setSensitivity(value: BlurSensitivity) {
        sensitivityState.value = value
        viewModelScope.launch { preferences.set(PrefKeys.blurSensitivity, value.name) }
    }

    fun showNewScan() {
        handle[NEW_SCAN] = true
    }

    /** Start Scan, Try Again and Scan Again. */
    override fun reload() = scan()

    fun scan() {
        handle[NEW_SCAN] = false
        val sensitivity = sensitivity.value
        val media = media
        val scanner = scanner
        scans.start(TOOL, STAMP, BlurryResult.serializer(), BlurryCheckpoint.serializer()) {
            scanner.scan(this, sensitivity, media.query(MediaQueries.photos)).also { recordCount(it.photos.size) }
        }
    }

    /** Stops the scan; its checkpoint stays, so the next scan of the same library and sensitivity resumes. */
    fun cancel() = scans.cancel(TOOL)

    companion object {
        val TOOL = CleanupTool.Blurry

        /** The Swipe deck key (PRD §2.1). */
        const val DECK = "blurry"

        /** One result per tool: the sensitivity is inside the result, so a changed setting can offer a rescan. */
        const val STAMP = "v1"
        val SORTS = listOf(ItemSort.Newest, ItemSort.Oldest, ItemSort.Largest)
        private const val TAB = "blurry.tab"
        private const val NEW_SCAN = "blurry.newScan"
        private const val RESULT_AT = "blurry.resultAt"
    }
}
