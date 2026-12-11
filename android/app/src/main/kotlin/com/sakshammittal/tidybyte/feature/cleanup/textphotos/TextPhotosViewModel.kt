package com.sakshammittal.tidybyte.feature.cleanup.textphotos

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import com.sakshammittal.tidybyte.core.data.api.ScanRepository
import com.sakshammittal.tidybyte.core.media.api.AccessRepository
import com.sakshammittal.tidybyte.core.media.api.CleanupTool
import com.sakshammittal.tidybyte.core.media.api.MediaItem
import com.sakshammittal.tidybyte.core.media.api.MediaRepository
import com.sakshammittal.tidybyte.core.media.delete.CleanupDeleteFlow
import com.sakshammittal.tidybyte.feature.cleanup.common.ItemSort
import com.sakshammittal.tidybyte.feature.cleanup.common.SavedItem
import com.sakshammittal.tidybyte.feature.cleanup.common.ScanListViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

/**
 * Text Photos (PRD §3.2, iOS `TextPhotosViewModel`). The scan runs in [scans], so it outlives the screen. [items] holds
 * every live text photo of the saved result; [age] narrows it without a new scan, against the scan's own time. The age,
 * the sort and the marks live in [handle] (SAFE-13); a mark that the age hides is dropped (iOS `formIntersection`).
 */
class TextPhotosViewModel(
    handle: SavedStateHandle,
    scans: ScanRepository,
    media: MediaRepository,
    access: AccessRepository,
    deleteFlow: CleanupDeleteFlow,
    appScope: CoroutineScope,
    private val scanner: TextPhotoScanner,
    private val clock: () -> Long = System::currentTimeMillis,
) : ScanListViewModel<TextPhotoResult>(
    handle, scans, media, access, deleteFlow, TOOL, appScope, TextPhotoPolicy.defaultSort, STAMP, TextPhotoResult.serializer(),
    itemsOf = { it.photos },
) {
    val age: StateFlow<TextPhotoAge> = handle.getStateFlow(AGE, TextPhotoPolicy.defaultAge)

    /** "New Scan" was tapped: the screen shows the start screen over the saved result (iOS `discardForNewScan`). */
    val newScan: StateFlow<Boolean> = handle.getStateFlow(NEW_SCAN, false)

    /** Photos the scan could not load, and photos whose text recognition failed. */
    val skipped: StateFlow<Int> = saved.map { it?.value?.skipped ?: 0 }.stateIn(viewModelScope, SharingStarted.Eagerly, 0)
    val failed: StateFlow<Int> = saved.map { it?.value?.failed ?: 0 }.stateIn(viewModelScope, SharingStarted.Eagerly, 0)

    override val visible: StateFlow<List<MediaItem>?> = combine(items, saved, age, sort) { items, saved, age, sort ->
        if (items == null || saved == null) null else TextPhotoPolicy.visible(items, age, saved.value.scannedAtMs, sort)
    }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    /** A saved photo also leaves when it is edited, now a favorite or now a screenshot, which partial access can see. */
    override val checksWithoutFullAccess: Boolean get() = true

    override fun stale(items: List<SavedItem>, now: Map<String, MediaItem>, full: Boolean): Set<String> =
        items.filter { TextPhotoPolicy.isStale(it.item(), now[it.key], full) }.mapTo(HashSet()) { it.key }

    /** iOS records the count for the chosen age (`ScanResults.record`). The handle, not [age]: the base `init` can call it first. */
    override fun liveCount() = shown(handle.get<TextPhotoAge>(AGE) ?: TextPhotoPolicy.defaultAge).size

    /** The rows for [age] now; [visible] follows a dispatch later. */
    private fun shown(age: TextPhotoAge): List<MediaItem> {
        val scannedAt = saved.value?.value?.scannedAtMs ?: return emptyList()
        return TextPhotoPolicy.visible(items.value.orEmpty(), age, scannedAt, sort.value)
    }

    fun chooseAge(value: TextPhotoAge) {
        handle[AGE] = value
        val keep = shown(value).mapTo(HashSet()) { it.key }
        deselectAll(items.value.orEmpty().filter { it.key !in keep })
        if (saved.value != null) recordCount()
    }

    fun showNewScan() {
        handle[NEW_SCAN] = true
    }

    /** Start Scan and Try Again. */
    override fun reload() {
        handle[NEW_SCAN] = false
        val media = media
        val scanner = scanner
        val clock = clock
        val age = age.value
        scans.start(TOOL, STAMP, TextPhotoResult.serializer(), TextPhotoCheckpoint.serializer()) {
            val now = clock()
            scanner.scan(this, now, media.query(TextPhotoPolicy.candidates(now))).also { result ->
                val shown = TextPhotoPolicy.visible(result.photos.map { it.item() }, age, result.scannedAtMs, ItemSort.Oldest)
                recordCount(shown.size)
            }
        }
    }

    /** Stops the scan; its checkpoint stays, so the next scan of the same candidates resumes. */
    fun cancel() = scans.cancel(TOOL)

    companion object {
        val TOOL = CleanupTool.TextPhotos

        /** One result: the age is a view filter, not a scan setting. Bump when the result changes meaning. */
        const val STAMP = "v1"
        private const val AGE = "textPhotos.age"
        private const val NEW_SCAN = "textPhotos.newScan"
    }
}
