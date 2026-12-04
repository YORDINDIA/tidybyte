package com.sakshammittal.tidybyte.core.work.snapshot

import android.content.Context
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import kotlin.coroutines.cancellation.CancellationException

/** The daily snapshot. A failed write retries with the WorkManager backoff. */
class SnapshotWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val writer = writer ?: return Result.retry()
        return try {
            writer.write()
            Result.success()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Daily snapshot failed", e)
            Result.retry()
        }
    }

    companion object {
        private const val TAG = "SnapshotWorker"

        /**
         * shortcut: set by [SnapshotScheduler.start], which `TidyApplication.onCreate` runs before any worker, because
         * `AppContainer` has no writer yet. Read `(applicationContext as TidyApplication).container` once it has one.
         */
        @Volatile
        internal var writer: SnapshotWriter? = null
    }
}
