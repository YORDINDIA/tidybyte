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
import com.sakshammittal.tidybyte.feature.cleanup.common.ScanListViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

/**
 * Text Photos (PRD §3.2, iOS `TextPhotosViewModel`). The scan runs in [scans], so it outlives the screen. [items] holds
 * every live text photo of the saved result: a saved photo that is gone, edited, or now a favorite or a screenshot
 * ([TextPhotoPolicy.isStale]) leaves it. [age] narrows it without a new scan, against the scan's own time. The age, the
 * sort and the marks live in [handle] (SAFE-13); a mark that the age hides is dropped (iOS `formIntersection`).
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
    isStale = { saved, now, full -> TextPhotoPolicy.isStale(saved.item(), now, full) },
) {
    val age: StateFlow<TextPhotoAge> = handle.getStateFlow(AGE, TextPhotoPolicy.defaultAge)

    /** Photos the scan could not load, and photos whose text recognition failed. */
    val skipped: StateFlow<Int> = saved.map { it?.value?.skipped ?: 0 }.stateIn(viewModelScope, SharingStarted.Eagerly, 0)
    val failed: StateFlow<Int> = saved.map { it?.value?.failed ?: 0 }.stateIn(viewModelScope, SharingStarted.Eagerly, 0)

    override val visible: StateFlow<List<MediaItem>?> = combine(items, saved, age, sort) { items, saved, age, sort ->
        if (items == null || saved == null) null else TextPhotoPolicy.visible(items, age, saved.value.scannedAtMs, sort)
    }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    /**
     * The rows for [age] now; [visible] follows a dispatch later. Reads the age from [handle], not [age]: the base class
     * can count while this class is still being built.
     */
    private fun shown(age: TextPhotoAge = handle[AGE] ?: TextPhotoPolicy.defaultAge): List<MediaItem> {
        val scannedAt = saved.value?.value?.scannedAtMs ?: return emptyList()
        return TextPhotoPolicy.visible(items.value.orEmpty(), age, scannedAt, sort.value)
    }

    /** iOS records the count for the chosen age (`ScanResults.record`); it survives the library change of a delete. */
    override fun liveCount() = shown().size

    fun chooseAge(value: TextPhotoAge) {
        handle[AGE] = value
        val keep = shown(value).mapTo(HashSet()) { it.key }
        deselectAll(items.value.orEmpty().filter { it.key !in keep })
        if (saved.value != null) recordCount()
    }

    /** Start Scan, Try Again, Scan Again and New Scan. */
    override fun reload() {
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
    }
}
