package com.sakshammittal.tidybyte.core.work.snapshot

import android.util.Log
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequest
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import com.sakshammittal.tidybyte.core.media.api.LibraryChangeSource
import java.util.concurrent.TimeUnit
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.launch

/**
 * When snapshots are written (PRD §7): 1500 ms after the last library change, once a day in [SnapshotWorker], and
 * when the app comes to the foreground on a day with no snapshot yet.
 */
class SnapshotScheduler(
    private val scope: CoroutineScope,
    private val library: LibraryChangeSource,
    private val writer: SnapshotWriter,
    private val workManager: WorkManager,
) {
    /** Call once, on the main thread, from `TidyApplication.onCreate` with the process lifecycle. */
    @OptIn(FlowPreview::class)
    fun start(processLifecycle: Lifecycle) {
        SnapshotWorker.writer = writer
        workManager.enqueueUniquePeriodicWork(WORK_NAME, ExistingPeriodicWorkPolicy.KEEP, dailyRequest())
        scope.launch {
            library.changes.debounce(DEBOUNCE_MS).collect { logFailure { writer.write() } }
        }
        processLifecycle.addObserver(
            object : DefaultLifecycleObserver {
                override fun onStart(owner: LifecycleOwner) {
                    scope.launch { runDailyIfNeeded() }
                }
            },
        )
    }

    /** The foreground check: writes only when today has no snapshot yet. */
    suspend fun runDailyIfNeeded() = logFailure { if (!writer.hasToday()) writer.write() }

    // appScope has no exception handler: one failed write must not crash the app or stop the change collector.
    private suspend fun logFailure(block: suspend () -> Unit) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Snapshot write failed", e)
        }
    }

    companion object {
        const val WORK_NAME = "storage-snapshot"
        const val DEBOUNCE_MS = 1_500L
        private const val TAG = "SnapshotScheduler"

        /** Every 24 h, only when the battery is not low. Never a network constraint (SAFE-12). */
        fun dailyRequest(): PeriodicWorkRequest = PeriodicWorkRequestBuilder<SnapshotWorker>(24, TimeUnit.HOURS)
            .setConstraints(Constraints.Builder().setRequiresBatteryNotLow(true).build())
            .build()
    }
}
