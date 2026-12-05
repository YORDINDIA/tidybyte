package com.sakshammittal.tidybyte.feature.cleanup.blurry

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import com.sakshammittal.tidybyte.core.data.api.ScanRepository
import com.sakshammittal.tidybyte.core.data.prefs.PrefKeys
import com.sakshammittal.tidybyte.core.data.prefs.Preferences
import com.sakshammittal.tidybyte.core.media.api.AccessRepository
import com.sakshammittal.tidybyte.core.media.api.BlurSensitivity
import com.sakshammittal.tidybyte.core.media.api.CleanupTool
import com.sakshammittal.tidybyte.core.media.api.MediaItem
import com.sakshammittal.tidybyte.core.media.api.MediaQueries
import com.sakshammittal.tidybyte.core.media.api.MediaRepository
import com.sakshammittal.tidybyte.core.media.delete.CleanupDeleteFlow
import com.sakshammittal.tidybyte.feature.cleanup.common.ItemSort
import com.sakshammittal.tidybyte.feature.cleanup.common.ScanListViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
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
    scans: ScanRepository,
    media: MediaRepository,
    access: AccessRepository,
    deleteFlow: CleanupDeleteFlow,
    appScope: CoroutineScope,
    private val preferences: Preferences,
    private val scanner: BlurryScanner,
) : ScanListViewModel<BlurryResult>(
    handle, scans, media, access, deleteFlow, TOOL, appScope, ItemSort.Newest, STAMP, BlurryResult.serializer(),
    itemsOf = { result -> result.photos.map { it.item } },
) {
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

    init {
        // shortcut: an older settings emission can land just after setSensitivity and hold the old value for a few
        // ms; count the writes in flight and skip emissions until they end if a scan ever starts with a stale value.
        viewModelScope.launch {
            preferences.settings.map { it.blurSensitivity }.distinctUntilChanged().collect { sensitivityState.value = it }
        }
    }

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
    }
}
