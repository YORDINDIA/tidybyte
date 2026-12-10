package com.sakshammittal.tidybyte.feature.cleanup.photocompression

import android.util.Log
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import com.sakshammittal.tidybyte.core.data.db.CompressionMediaType
import com.sakshammittal.tidybyte.core.data.prefs.AppSettings
import com.sakshammittal.tidybyte.core.data.prefs.PrefKeys
import com.sakshammittal.tidybyte.core.data.prefs.Preferences
import com.sakshammittal.tidybyte.core.media.api.CleanupTool
import com.sakshammittal.tidybyte.core.media.api.MediaItem
import com.sakshammittal.tidybyte.core.media.api.MediaQueries
import com.sakshammittal.tidybyte.core.media.api.MediaRepository
import com.sakshammittal.tidybyte.core.media.delete.CleanupDeleteFlow
import com.sakshammittal.tidybyte.core.work.compression.CompressionRunner
import com.sakshammittal.tidybyte.feature.cleanup.common.CompressionMessage
import com.sakshammittal.tidybyte.feature.cleanup.common.CompressionRow
import com.sakshammittal.tidybyte.feature.cleanup.common.CompressionSession
import com.sakshammittal.tidybyte.feature.cleanup.common.ItemSort
import com.sakshammittal.tidybyte.feature.cleanup.common.ItemToolViewModel
import com.sakshammittal.tidybyte.feature.cleanup.common.KeepReason
import java.io.File
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** The preset of each row: its own choice, else the default from Settings (`defaultPhotoCompressionPreset`). */
data class PhotoPresets(val chosen: Map<String, PhotoPreset> = emptyMap(), val default: PhotoPreset = PhotoPreset.High) {
    fun of(item: MediaItem): PhotoPreset = chosen[item.key] ?: default
}

/**
 * Photo Compression (PRD §3.3, iOS `PhotoCompressionViewModel`). The list is a library query, so it follows each
 * library change. The marks and Show All live in the handle (SAFE-13); the per-row presets and the measured sizes
 * live in memory, as on iOS. The batch runs in [compression], so it outlives this screen.
 */
class PhotoCompressionViewModel(
    private val handle: SavedStateHandle,
    media: MediaRepository,
    deleteFlow: CleanupDeleteFlow,
    appScope: CoroutineScope,
    private val compression: CompressionRunner,
    private val preferences: Preferences,
    private val compressor: PhotoCompressor,
    private val cacheDir: File,
) : ItemToolViewModel(
    handle, media, deleteFlow, TOOL, appScope, ItemSort.Largest, MediaQueries.photos,
    excludedKeys = { compression.ownCopies() + compression.alreadyCompressed() },
    filter = { PhotoCompressionPolicy.listed(it, emptySet()) },
) {
    val session = CompressionSession(compression, CompressionMediaType.Photo, viewModelScope)

    private val settings: StateFlow<AppSettings?> = preferences.settings.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    val showAll: StateFlow<Boolean> = handle.getStateFlow(SHOW_ALL, false)

    val photoSort: StateFlow<PhotoSort> =
        settings.map { PhotoSort.of(it?.photoCompressionSortOrder) }.stateIn(viewModelScope, SharingStarted.Eagerly, PhotoSort.RecentlyAdded)

    /** The screen's own switch; its default comes from Settings (PRD §3.3). */
    val deleteOriginals: StateFlow<Boolean> = combine(handle.getStateFlow<Boolean?>(DELETE, null), settings) { choice, settings ->
        choice ?: settings?.deletePhotoOriginalsAfterCompression ?: true
    }.stateIn(viewModelScope, SharingStarted.Eagerly, true)

    private val chosen = MutableStateFlow(emptyMap<String, PhotoPreset>())
    val presets: StateFlow<PhotoPresets> = combine(chosen, settings, ::presetsOf).stateIn(viewModelScope, SharingStarted.Eagerly, PhotoPresets())

    private val sizes = MutableStateFlow(emptyMap<String, Long>())

    /** "Check Result Sizes" by [sizeKey]: the real size, or 0 when the limit cannot be reached. */
    val measured: StateFlow<Map<String, Long>> = sizes.asStateFlow()

    private val checking = MutableStateFlow(false)
    val measuring: StateFlow<Boolean> = checking.asStateFlow()
    private var measureJob: Job? = null

    val rows: StateFlow<Map<String, CompressionRow>> = session.rows().stateIn(viewModelScope, SharingStarted.Eagerly, emptyMap())

    override val visible: StateFlow<List<MediaItem>?> = combine(items, showAll, photoSort) { items, all, sort ->
        items?.let { sort.sort(if (all) it else it.filter(PhotoCompressionPolicy::shrinks)) }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    fun setShowAll(value: Boolean) {
        handle[SHOW_ALL] = value
    }

    fun setPhotoSort(value: PhotoSort) {
        viewModelScope.launch { preferences.set(PrefKeys.photoCompressionSortOrder, value.raw) }
    }

    fun setDeleteOriginals(value: Boolean) {
        handle[DELETE] = value
    }

    fun setPreset(item: MediaItem, preset: PhotoPreset) = chosen.update { it + (item.key to preset) }

    /** The bar's quality menu: one preset for every mark. */
    fun setPreset(items: List<MediaItem>, preset: PhotoPreset) = chosen.update { it + items.associate { item -> item.key to preset } }

    /** "Check Result Sizes": encodes [selected] without saving (iOS `measureSelected`). Sizes already known are kept. */
    fun measure(selected: List<MediaItem>) {
        if (checking.value || session.progress.value?.running == true) return
        val presets = presetsOf(chosen.value, settings.value)
        val todo = selected.filter { item ->
            val preset = presets.of(item)
            item.sizeBytes > 0 && sizeKey(item, preset) !in sizes.value && !PhotoCompressionPolicy.alreadyUnder(item, preset)
        }
        if (todo.isEmpty()) return
        checking.value = true
        measureJob = viewModelScope.launch {
            try {
                for (item in todo) {
                    val preset = presets.of(item)
                    val out = File.createTempFile("measure", null, cacheDir)
                    try {
                        val size = if (compressor.compress(item, preset, out) == null) 0L else out.length()
                        sizes.update { it + (sizeKey(item, preset) to size) }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        // A failed load is not "can't fit": say what failed and go on (iOS `measureFailure`).
                        Log.e(TAG, "Size check of ${item.key} failed", e)
                        session.show(CompressionMessage.Error(e.localizedMessage ?: e.toString()))
                    } finally {
                        out.delete() // In cacheDir: the check's own temp file.
                    }
                }
            } finally {
                checking.value = false
            }
        }
    }

    /**
     * Compress on the marks. A photo of unknown size (COMP-07, SAFE-19) and one already under its limit never reach
     * the runner: they keep their original with the reason.
     */
    fun compress(selected: List<MediaItem>) {
        measureJob?.cancel()
        val presets = presetsOf(chosen.value, settings.value)
        val settled = HashMap<String, CompressionRow>()
        val send = selected.filter { item ->
            val preset = presets.of(item)
            when {
                item.sizeBytes <= 0 -> settled[item.key] = CompressionRow.KeptOriginal(KeepReason.SizeUnknown)
                PhotoCompressionPolicy.alreadyUnder(item, preset) ->
                    settled[item.key] = CompressionRow.KeptOriginal(KeepReason.AlreadyUnder, preset.targetBytes!!)
                else -> return@filter true
            }
            false
        }
        val encoder = PhotoBatchEncoder(send.associate { it.key to presets.of(it) }, compressor) { key ->
            session.skip(key, CompressionRow.KeptOriginal(KeepReason.CannotFit))
        }
        session.start(send, encoder, deleteOriginals.value, settled)
    }

    fun stop() = session.stop()

    // Read at the tap, not from [presets]: a choice made just before it may not have reached that flow yet.
    private fun presetsOf(chosen: Map<String, PhotoPreset>, settings: AppSettings?) =
        PhotoPresets(chosen, PhotoPreset.of(settings?.defaultPhotoCompressionPreset) ?: PhotoPreset.High)

    override fun onCleared() {
        measureJob?.cancel()
        super.onCleared()
    }

    companion object {
        val TOOL = CleanupTool.PhotoCompression
        private const val TAG = "PhotoCompression"
        private const val SHOW_ALL = "photoCompression.showAll"
        private const val DELETE = "photoCompression.deleteOriginals"

        fun sizeKey(item: MediaItem, preset: PhotoPreset) = "${item.key}|${preset.id}"
    }
}
