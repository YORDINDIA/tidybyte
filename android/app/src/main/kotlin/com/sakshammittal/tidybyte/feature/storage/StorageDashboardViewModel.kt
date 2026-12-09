package com.sakshammittal.tidybyte.feature.storage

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
import com.sakshammittal.tidybyte.core.media.api.MediaQueries
import com.sakshammittal.tidybyte.core.media.api.MediaRepository
import com.sakshammittal.tidybyte.core.media.api.TrashedItem
import com.sakshammittal.tidybyte.core.work.snapshot.DeviceStorage
import com.sakshammittal.tidybyte.core.work.snapshot.DeviceStorageSource
import com.sakshammittal.tidybyte.core.work.snapshot.LibraryStats
import java.time.LocalDate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/** The "Where your storage goes" mode (iOS `BreakdownMode`). */
enum class BreakdownMode { Year, Source }

/** One library read. [sizeUnknown] is true when an item has no size, so a total is "Size unknown" (SAFE-19). */
data class LibraryFigures(
    val stats: LibraryStats,
    val byYear: List<StorageGroup>,
    val bySource: List<StorageGroup>,
    val sizeUnknown: Boolean,
)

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
)

/**
 * The Storage dashboard (AND-37, PRD §4.1). One library read per library change, access change and pull to refresh.
 * A failed read keeps the figures on screen. [writeSnapshot] is `SnapshotWriter.write`; it runs in [appScope], so a
 * rotation during a refresh keeps the write.
 */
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
) : ViewModel() {
    private val figures = MutableStateFlow<LibraryFigures?>(null)
    private val deviceStorage = MutableStateFlow<DeviceStorage?>(null)
    private val trashed = MutableStateFlow<List<TrashedItem>>(emptyList())
    private val refreshing = MutableStateFlow(false)
    private val partial = access.state.map { it.media == MediaAccess.Partial }.distinctUntilChanged()
    private val mode = handle.getStateFlow(MODE_KEY, BreakdownMode.Source)
    private val history = storage.since(LocalDate.now().minusDays(HISTORY_DAYS - 1L).toEpochDay())

    private val live = combine(figures, deviceStorage, trashed, refreshing) { f, d, t, r -> Live(f, d, t, r) }
    private val withPartial = combine(live, partial) { l, p -> l to p }

    val state: StateFlow<StorageDashboardState> = combine(withPartial, mode, history, ledger.summary) { (l, p), m, h, s ->
        StorageDashboardState(
            figures = l.figures,
            device = l.device,
            partial = p,
            history = h,
            trashed = l.trashed,
            lifetimeFreedBytes = s.lifetimeFreedBytes,
            lifetimeItemCount = s.lifetimeItemCount,
            mode = m,
            refreshing = l.refreshing,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), StorageDashboardState())

    init {
        viewModelScope.launch {
            combine(media.epoch, partial) { _, _ -> Unit }.collectLatest { reload() }
        }
    }

    fun setMode(mode: BreakdownMode) {
        handle[MODE_KEY] = mode
    }

    /** Pull to refresh: today's snapshot, then the figures again. */
    fun refresh() {
        if (refreshing.value) return
        appScope.launch {
            refreshing.value = true
            try {
                writeSnapshot()
                reload()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Snapshot write failed", e)
            } finally {
                refreshing.value = false
            }
        }
    }

    private suspend fun reload() {
        try {
            val items = media.query(MediaQueries.all)
            val threshold = preferences.settings.first().largeFileThresholdBytes
            val usage = device.read()
            deviceStorage.value = usage
            figures.value = LibraryFigures(
                stats = LibraryStats.build(items, threshold, usage),
                byYear = StorageBucketer.byYear(items),
                bySource = StorageBucketer.bySource(items),
                sizeUnknown = items.any { it.sizeBytes <= 0 },
            )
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
