package com.sakshammittal.tidybyte.feature.cleanup.videocompression

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import com.sakshammittal.tidybyte.core.data.db.CompressionMediaType
import com.sakshammittal.tidybyte.core.data.prefs.AppSettings
import com.sakshammittal.tidybyte.core.data.prefs.Preferences
import com.sakshammittal.tidybyte.core.media.api.CleanupTool
import com.sakshammittal.tidybyte.core.media.api.MediaItem
import com.sakshammittal.tidybyte.core.media.api.MediaQueries
import com.sakshammittal.tidybyte.core.media.api.MediaRepository
import com.sakshammittal.tidybyte.core.media.delete.CleanupDeleteFlow
import com.sakshammittal.tidybyte.core.work.compression.CompressionRunner
import com.sakshammittal.tidybyte.feature.cleanup.common.CompressionRow
import com.sakshammittal.tidybyte.feature.cleanup.common.CompressionSession
import com.sakshammittal.tidybyte.feature.cleanup.common.ItemSort
import com.sakshammittal.tidybyte.feature.cleanup.common.ItemToolViewModel
import com.sakshammittal.tidybyte.feature.cleanup.common.KeepReason
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update

/** The preset of each row: its own choice, else the default from Settings (`defaultCompressionPreset`). */
data class VideoPresets(val chosen: Map<String, VideoPreset> = emptyMap(), val default: VideoPreset = VideoPreset.Hd1080) {
    fun of(item: MediaItem): VideoPreset = chosen[item.key] ?: default
}

/**
 * Video Compression (PRD §3.3, iOS `VideoCompressionViewModel`). The list is a library query; the marks and the sort
 * live in the handle (SAFE-13), the per-row presets in memory, as on iOS. The batch runs in [compression], so it
 * outlives this screen. [fraction] is the running export's progress, for its row.
 */
class VideoCompressionViewModel(
    private val handle: SavedStateHandle,
    media: MediaRepository,
    deleteFlow: CleanupDeleteFlow,
    appScope: CoroutineScope,
    compression: CompressionRunner,
    preferences: Preferences,
    private val transcoder: VideoTranscoder,
    fraction: Flow<Float?>,
) : ItemToolViewModel(
    handle, media, deleteFlow, TOOL, appScope, ItemSort.Largest, MediaQueries.videos,
    excludedKeys = { compression.ownCopies() + compression.alreadyCompressed() },
    filter = { VideoCompressionPolicy.listed(it, emptySet()) },
) {
    val session = CompressionSession(compression, CompressionMediaType.Video, viewModelScope)

    private val settings: StateFlow<AppSettings?> = preferences.settings.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    /** The screen's own switch; its default comes from Settings (PRD §3.3). */
    val deleteOriginals: StateFlow<Boolean> = combine(handle.getStateFlow<Boolean?>(DELETE, null), settings) { choice, settings ->
        choice ?: settings?.deletePhotoOriginalsAfterCompression ?: true
    }.stateIn(viewModelScope, SharingStarted.Eagerly, true)

    private val chosen = MutableStateFlow(emptyMap<String, VideoPreset>())
    val presets: StateFlow<VideoPresets> = combine(chosen, settings, ::presetsOf).stateIn(viewModelScope, SharingStarted.Eagerly, VideoPresets())

    val rows: StateFlow<Map<String, CompressionRow>> = session.rows(fraction).stateIn(viewModelScope, SharingStarted.Eagerly, emptyMap())

    override val visible: StateFlow<List<MediaItem>?> =
        combine(items, sort) { items, sort -> sorted(items, sort) }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    fun setDeleteOriginals(value: Boolean) {
        handle[DELETE] = value
    }

    fun setPreset(item: MediaItem, preset: VideoPreset) = chosen.update { it + (item.key to preset) }

    /** The bar's quality menu: one preset for every mark. */
    fun setPreset(items: List<MediaItem>, preset: VideoPreset) = chosen.update { it + items.associate { item -> item.key to preset } }

    /** Compress the marks. A video of unknown size (COMP-07, SAFE-19) never reaches the runner. */
    fun compress(selected: List<MediaItem>) {
        val presets = presetsOf(chosen.value, settings.value)
        val (send, unknown) = selected.partition { it.sizeBytes > 0 }
        val settled = unknown.associate { it.key to CompressionRow.KeptOriginal(KeepReason.SizeUnknown) }
        session.start(send, VideoBatchEncoder(send.associate { it.key to presets.of(it) }, transcoder), deleteOriginals.value, settled)
    }

    fun stop() = session.stop()

    // Read at the tap, not from [presets]: a choice made just before it may not have reached that flow yet.
    private fun presetsOf(chosen: Map<String, VideoPreset>, settings: AppSettings?) =
        VideoPresets(chosen, VideoPreset.of(settings?.defaultCompressionPreset))

    companion object {
        val TOOL = CleanupTool.VideoCompression
        private const val DELETE = "videoCompression.deleteOriginals"
    }
}
