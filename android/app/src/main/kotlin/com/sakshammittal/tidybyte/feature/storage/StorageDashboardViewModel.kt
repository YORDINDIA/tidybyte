package com.sakshammittal.tidybyte.feature.storage

import android.provider.MediaStore
import android.util.Log
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.sakshammittal.tidybyte.core.data.api.CleanupLedger
import com.sakshammittal.tidybyte.core.data.db.StorageDao
import com.sakshammittal.tidybyte.core.data.db.StorageSnapshot
import com.sakshammittal.tidybyte.core.data.prefs.Preferences
import com.sakshammittal.tidybyte.core.media.api.AccessRepository
import com.sakshammittal.tidybyte.core.media.api.MediaAccess
import com.sakshammittal.tidybyte.core.media.api.MediaItem
import com.sakshammittal.tidybyte.core.media.api.MediaQueries
import com.sakshammittal.tidybyte.core.media.api.MediaRepository
import com.sakshammittal.tidybyte.core.media.api.TrashedItem
import com.sakshammittal.tidybyte.core.work.snapshot.DeviceStorage
import com.sakshammittal.tidybyte.core.work.snapshot.DeviceStorageSource
import com.sakshammittal.tidybyte.core.work.snapshot.LibraryKind
import com.sakshammittal.tidybyte.core.work.snapshot.LibraryStats
import com.sakshammittal.tidybyte.core.work.snapshot.ReclaimBucketer
import com.sakshammittal.tidybyte.core.work.snapshot.ReclaimKind
import java.time.LocalDate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** The "Where your storage goes" mode (iOS `BreakdownMode`). */
enum class BreakdownMode { Year, Source }

/**
 * One library read. A kind, win or group with an item of no size shows "Size unknown", not a number (SAFE-19).
 * [primaryMediaBytes] counts only the primary volume, the one the device figures describe.
 */
data class LibraryFigures(
    val stats: LibraryStats,
    val byYear: List<StorageGroup>,
    val bySource: List<StorageGroup>,
    val unknownKinds: Set<LibraryKind> = emptySet(),
    val unknownWins: Set<ReclaimKind> = emptySet(),
    val primaryMediaBytes: Long = stats.mediaBytes,
    val primaryMediaUnknown: Boolean = false,
) {
    /** True when an item has no size, so the library total is "Size unknown". */
    val sizeUnknown: Boolean get() = unknownKinds.isNotEmpty()

    companion object {
        fun build(items: List<MediaItem>, largeFileThresholdBytes: Long, device: DeviceStorage): LibraryFigures {
            val unknown = items.filter { it.sizeBytes <= 0 }
            val primary = items.filter { it.volume == MediaStore.VOLUME_EXTERNAL_PRIMARY }
            return LibraryFigures(
                stats = LibraryStats.build(items, largeFileThresholdBytes, device),
                byYear = StorageBucketer.byYear(items),
                bySource = StorageBucketer.bySource(items),
                unknownKinds = unknown.mapTo(HashSet(), LibraryStats::kindOf),
                unknownWins = unknown.mapNotNullTo(HashSet()) { ReclaimBucketer.kindOf(it, largeFileThresholdBytes) },
                primaryMediaBytes = primary.sumOf { it.sizeBytes.coerceAtLeast(0) },
                primaryMediaUnknown = primary.any { it.sizeBytes <= 0 },
            )
        }
    }
}

/** The byte sum of [items], or null when one has no size, so the total shows "Size unknown" (SAFE-19). */
internal fun knownTotal(items: List<MediaItem>): Long? =
    if (items.any { it.sizeBytes <= 0 }) null else items.sumOf { it.sizeBytes }

data class StorageDashboardState(
    /** Null until the first read ends. */
    val figures: LibraryFigures? = null,
    val device: DeviceStorage? = null,
    val partial: Boolean = false,
    val history: List<StorageSnapshot> = emptyList(),
    val trashed: List<TrashedItem> = emptyList(),
    val lifetimeFreedBytes: Long = 0,
    val lifetimeItemCount: Int = 0,
    val mode: BreakdownMode = BreakdownMode.Source,
    val refreshing: Boolean = false,
    val loading: Boolean = false,
)

/**
 * The Storage dashboard (AND-37, PRD §4.1). One library read per library change, access change, threshold change and
 * pull to refresh, while the screen is shown. A failed read keeps the figures on screen. [writeSnapshot] is
 * `SnapshotWriter.write`; it runs in [appScope], so a rotation during a refresh keeps the write.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class StorageDashboardViewModel(
    private val handle: SavedStateHandle,
    private val media: MediaRepository,
    private val access: AccessRepository,
    private val preferences: Preferences,
    private val storage: StorageDao,
    private val device: DeviceStorageSource,
    private val ledger: CleanupLedger,
    private val writeSnapshot: suspend () -> Unit,
    private val appScope: CoroutineScope,
    private val today: () -> Long = { LocalDate.now().toEpochDay() },
) : ViewModel() {
    private val figures = MutableStateFlow<LibraryFigures?>(null)
    private val deviceStorage = MutableStateFlow<DeviceStorage?>(null)
    private val trashed = MutableStateFlow<List<TrashedItem>>(emptyList())
    private val refreshing = MutableStateFlow(false)
    private val partial = access.state.map { it.media == MediaAccess.Partial }.distinctUntilChanged()
    private val threshold = preferences.settings.map { it.largeFileThresholdBytes }.distinctUntilChanged()
    private val mode = handle.getStateFlow(MODE_KEY, BreakdownMode.Source)

    /** Bumped by a pull to refresh once its snapshot is written. */
    private val reloads = MutableStateFlow(0)

    /** The last [reloads] value a read served. Touched only by the [reads] collector. */
    private var servedReload = 0

    /**
     * One read per library change, access change, threshold change and refresh. It runs only while [state] has a
     * subscriber. Wait for the first read before showing totals so loading never looks like an empty library.
     */
    private val reads = combine(media.epoch, partial, threshold, reloads) { _, _, t, r -> t to r }
        .mapLatest { (t, r) ->
            reload(t)
            // The read after a refresh's snapshot ends the refresh.
            if (r != servedReload) {
                servedReload = r
                refreshing.value = false
            }
        }

    /** A failed read keeps the last history on screen; combine keeps a finished flow's last value. */
    private val history = flow {
        var read = false
        emitAll(
            storage.since(today() - (HISTORY_DAYS - 1))
                .onEach { read = true }
                .catch { e ->
                    Log.e(TAG, "History read failed", e)
                    if (!read) emit(emptyList())
                },
        )
    }

    private val live = combine(figures, deviceStorage, trashed, refreshing, reads) { f, d, t, r, _ -> Live(f, d, t, r) }
    private val withPartial = combine(live, partial) { l, p -> l to p }

    val state: StateFlow<StorageDashboardState> = combine(withPartial, mode, history, ledger.summary) { (l, p), m, h, s ->
        // The query's start day is fixed when the ViewModel is made; a tab root can outlive that day.
        val firstDay = today() - (HISTORY_DAYS - 1)
        StorageDashboardState(
            figures = l.figures,
            device = l.device,
            partial = p,
            history = h.filter { it.day >= firstDay },
            trashed = l.trashed,
            lifetimeFreedBytes = s.lifetimeFreedBytes,
            lifetimeItemCount = s.lifetimeItemCount,
            mode = m,
            refreshing = l.refreshing,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), StorageDashboardState(loading = true))

    fun setMode(mode: BreakdownMode) {
        handle[MODE_KEY] = mode
    }

    /** Pull to refresh: today's snapshot, then the figures again. The snapshot write runs in [appScope]. */
    fun refresh() {
        if (refreshing.value) return
        refreshing.value = true
        appScope.launch {
            try {
                writeSnapshot()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Snapshot write failed", e)
            }
            reloads.update { it + 1 }
        }
    }

    private suspend fun reload(threshold: Long) {
        try {
            val items = media.query(MediaQueries.all)
            val usage = device.read()
            deviceStorage.value = usage
            figures.value = LibraryFigures.build(items, threshold, usage)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // The last figures stay on screen; the next library change tries again.
            Log.e(TAG, "Library read failed", e)
        }
        try {
            trashed.value = media.trashed()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Trash read failed", e)
        }
    }

    private data class Live(
        val figures: LibraryFigures?,
        val device: DeviceStorage?,
        val trashed: List<TrashedItem>,
        val refreshing: Boolean,
    )

    private companion object {
        const val TAG = "StorageDashboard"
        const val MODE_KEY = "breakdownMode"
        const val HISTORY_DAYS = 30L
    }
}
