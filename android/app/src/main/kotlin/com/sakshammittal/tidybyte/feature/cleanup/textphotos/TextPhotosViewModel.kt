package com.sakshammittal.tidybyte.feature.cleanup.textphotos

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import com.sakshammittal.tidybyte.core.data.api.Saved
import com.sakshammittal.tidybyte.core.data.api.ScanRepository
import com.sakshammittal.tidybyte.core.media.api.AccessRepository
import com.sakshammittal.tidybyte.core.media.api.CleanupTool
import com.sakshammittal.tidybyte.core.media.api.MediaAccess
import com.sakshammittal.tidybyte.core.media.api.MediaItem
import com.sakshammittal.tidybyte.core.media.api.MediaRepository
import com.sakshammittal.tidybyte.core.media.delete.CleanupDeleteFlow
import com.sakshammittal.tidybyte.feature.cleanup.common.ItemListViewModel
import com.sakshammittal.tidybyte.feature.cleanup.common.ItemSort
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * Text Photos (PRD §3.2, iOS `TextPhotosViewModel`). The scan runs in [scans], so it outlives the screen. [items] holds
 * every live text photo of the saved result; [age] narrows it without a new scan, against the scan's own time. The age,
 * the sort and the marks live in [handle] (SAFE-13); a mark that the age hides is dropped (iOS `formIntersection`).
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
) : ItemListViewModel(handle, deleteFlow, TOOL, appScope, TextPhotoPolicy.defaultSort) {
    private val saved = MutableStateFlow<Saved<TextPhotoResult>?>(null)
    private val loaded = MutableStateFlow(false)

    /** Saved photos that are gone, edited, or now a favorite or a screenshot ([TextPhotoPolicy.isStale]). */
    private var stale = emptySet<String>()

    /** Trashed or dropped by this tool's delete, until a Restore. */
    private var deleted = emptySet<String>()

    val age: StateFlow<TextPhotoAge> = handle.getStateFlow(AGE, TextPhotoPolicy.defaultAge)

    /** Photos the scan could not load, and photos whose text recognition failed. */
    val skipped: StateFlow<Int> = saved.map { it?.value?.skipped ?: 0 }.stateIn(viewModelScope, SharingStarted.Eagerly, 0)
    val failed: StateFlow<Int> = saved.map { it?.value?.failed ?: 0 }.stateIn(viewModelScope, SharingStarted.Eagerly, 0)

    override val visible: StateFlow<List<MediaItem>?> = combine(items, saved, age, sort) { items, saved, age, sort ->
        if (items == null || saved == null) null else TextPhotoPolicy.visible(items, age, saved.value.scannedAtMs, sort)
    }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    /** For `rememberToolPhase`: every age counts, so an age with no match still shows the age control. */
    val resultCount: Flow<Int?> = combine(loaded, items) { loaded, items -> loaded to items?.size }.filter { it.first }.map { it.second }

    init {
        viewModelScope.launch {
            scans.result(TOOL, STAMP, TextPhotoResult.serializer()).collect { result ->
                // A new result starts unmarked (iOS); the result the marks belong to keeps them (SAFE-13).
                if (result != null && handle.get<Long>(RESULT_AT) != result.savedAt) {
                    handle[RESULT_AT] = result.savedAt
                    stale = emptySet()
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
    }

    /** The saved photos without the stale and deleted ones. */
    private fun republish() {
        publish(saved.value?.value?.photos?.filter { it.key !in deleted && it.key !in stale }?.map { it.item() })
    }

    private suspend fun prune() {
        val result = saved.value?.value ?: return
        // A read the provider could not answer changes nothing.
        val now = media.itemsForReconciliation(result.photos.map { it.key }) ?: return
        val full = access.state.value.media == MediaAccess.Full
        val found = result.photos.filter { TextPhotoPolicy.isStale(it.item(), now[it.key], full) }.mapTo(HashSet()) { it.key }
        if (found == stale) return
        stale = found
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

    /** The rows for [age] now; [visible] follows a dispatch later. */
    private fun shown(age: TextPhotoAge = this.age.value): List<MediaItem> {
        val scannedAt = saved.value?.value?.scannedAtMs ?: return emptyList()
        return TextPhotoPolicy.visible(items.value.orEmpty(), age, scannedAt, sort.value)
    }

    /** iOS records the count for the chosen age (`ScanResults.record`); it survives the library change of a delete. */
    private fun recordCount() = scans.recordCount(TOOL, shown().size)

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
        private const val RESULT_AT = "textPhotos.resultAt"
    }
}
