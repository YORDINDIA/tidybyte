package com.sakshammittal.tidybyte.core.work.snapshot

import android.content.Context
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.sakshammittal.tidybyte.app.TidyApplication
import kotlin.coroutines.cancellation.CancellationException

/** The daily snapshot. A failed write retries with the WorkManager backoff. */
class SnapshotWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        return try {
            (applicationContext as TidyApplication).container.snapshotWriter.write()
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
    }
}
