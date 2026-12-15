package com.sakshammittal.tidybyte.feature.cleanup.motionphotos

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import com.sakshammittal.tidybyte.core.analysis.api.AnalysisEngine
import com.sakshammittal.tidybyte.core.analysis.api.MotionPhotoInfo
import com.sakshammittal.tidybyte.core.data.db.CompressionMediaType
import com.sakshammittal.tidybyte.core.media.api.CleanupTool
import com.sakshammittal.tidybyte.core.media.api.MediaItem
import com.sakshammittal.tidybyte.core.media.api.MediaQueries
import com.sakshammittal.tidybyte.core.media.api.MediaRepository
import com.sakshammittal.tidybyte.core.media.delete.CleanupDeleteFlow
import com.sakshammittal.tidybyte.core.work.compression.CompressionRunner
import com.sakshammittal.tidybyte.core.work.compression.Encoder
import com.sakshammittal.tidybyte.feature.cleanup.common.CompressionRow
import com.sakshammittal.tidybyte.feature.cleanup.common.CompressionSession
import com.sakshammittal.tidybyte.feature.cleanup.common.ItemSort
import com.sakshammittal.tidybyte.feature.cleanup.common.ItemToolViewModel
import com.sakshammittal.tidybyte.feature.cleanup.common.KeepReason
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** A still already exists in both cases. Removing the copy clears the Kept row and allows a new conversion. */
internal val CompressionRow?.hasStill: Boolean
    get() = this == CompressionRow.Completed || this is CompressionRow.KeptOriginal && reason == KeepReason.BothVersions

/**
 * Motion Photos (AND-34, iOS `LivePhotosConverterViewModel`). The list is a name-rule query, and the parser confirms each
 * item before it is listed. The batch runs in [compression], so it outlives this screen. Delete Originals lives in the
 * handle: it holds for this session only.
 */
class MotionPhotoViewModel(
    private val handle: SavedStateHandle,
    media: MediaRepository,
    deleteFlow: CleanupDeleteFlow,
    appScope: CoroutineScope,
    compression: CompressionRunner,
    private val encoder: Encoder,
    private val analysis: AnalysisEngine,
    private val preview: suspend (MediaItem, MotionPhotoInfo) -> File,
    private val removeConvertedMarks: suspend (Set<String>) -> Unit = {},
) : ItemToolViewModel(
    handle, media, deleteFlow, TOOL, appScope, ItemSort.Largest, MediaQueries.photos,
    keepCompleted = true,
    excludedKeys = compression::excludedKeys,
    filter = MotionPhotoPolicy::listed,
) {
    val session = CompressionSession(compression, CompressionMediaType.MotionPhoto, viewModelScope)

    private val confirmed = MutableStateFlow<Map<String, MotionPhotoInfo>>(emptyMap())

    /** The parsed Motion Photos by key. Each row's estimate is its `videoLength`. */
    val infos: StateFlow<Map<String, MotionPhotoInfo>> = confirmed.asStateFlow()

    val rows: StateFlow<Map<String, CompressionRow>> = session.rows(flowOf(null)).stateIn(viewModelScope, SharingStarted.Eagerly, emptyMap())

    val deleteOriginals: StateFlow<Boolean> = handle.getStateFlow(DELETE, false)

    /** The cache file of the video that the player shows, or null when no player is open. */
    private val playing = MutableStateFlow<File?>(null)
    val playingFile: StateFlow<File?> = playing.asStateFlow()

    /** True when a preview could not be written. The screen shows the message once, then [dismissPlayError] clears it. */
    private val playFailed = MutableStateFlow(false)
    val playError: StateFlow<Boolean> = playFailed.asStateFlow()

    override val visible: StateFlow<List<MediaItem>?> =
        combine(items, sort, confirmed) { items, sort, infos -> sorted(items?.filter { it.key in infos }, sort) }
            .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    init {
        viewModelScope.launch {
            // Each converted key once: the rows change at every step of a batch, and the check reads the library.
            val removed = HashSet<String>()
            rows.collect { current ->
                complete(current.filterValues { it == CompressionRow.Completed }.keys)
                val saved = current.filterValues { it.hasStill }.keys - removed
                if (saved.isNotEmpty()) {
                    deselectAll(items.value.orEmpty().filter { it.key in saved })
                    val converted = saved.intersect(compression.alreadyCompressed())
                    if (converted.isNotEmpty()) {
                        removed += converted
                        removeConvertedMarks(converted)
                    }
                }
            }
        }
        viewModelScope.launch {
            items.collectLatest { list ->
                for (item in list.orEmpty()) {
                    if (item.key in confirmed.value) continue
                    analysis.motionPhoto(item)?.let { info -> confirmed.update { it + (item.key to info) } }
                }
            }
        }
    }

    fun setDeleteOriginals(value: Boolean) {
        handle[DELETE] = value
    }

    override fun isKept(key: String) = super.isKept(key) || rows.value[key].hasStill

    /** Converts [selected]. An item the parser has not confirmed, or that is already converted, is left out. */
    fun convert(selected: List<MediaItem>) {
        val candidates = selected.filter { it.key in confirmed.value && !isKept(it.key) }
        if (candidates.isEmpty()) return
        val saved = rows.value.filterValues { it.hasStill }
        session.start(candidates, encoder, deleteOriginals.value, settled = saved)
    }

    /** Convert All: every listed item. */
    fun convertAll() = convert(visible.value.orEmpty())

    fun stop() = session.stop()

    private var playJob: Job? = null

    /**
     * Extracts the video of [item] and opens the player. A failed write sets [playError]. A tap while a preview is being
     * written or shown does nothing: every play writes the same cache file.
     */
    fun play(item: MediaItem) {
        val info = confirmed.value[item.key] ?: return
        if (playJob?.isActive == true || playing.value != null) return
        playJob = viewModelScope.launch {
            try {
                playing.value = preview(item, info)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                playFailed.value = true
            }
        }
    }

    /** Closes the player. The cache file stays until the next play overwrites it. */
    fun closePlayer() {
        playing.value = null
    }

    fun dismissPlayError() {
        playFailed.value = false
    }

    companion object {
        val TOOL = CleanupTool.MotionPhotos
        private const val DELETE = "motionPhotos.deleteOriginals"
    }
}
