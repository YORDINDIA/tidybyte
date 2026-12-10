package com.sakshammittal.tidybyte.core.work.compression

import android.annotation.SuppressLint
import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.sakshammittal.tidybyte.R
import com.sakshammittal.tidybyte.core.data.db.CompressionMediaType
import kotlinx.coroutines.flow.takeWhile

/**
 * Keeps the process in the foreground while [CompressionRunner.active] runs a batch, and shows its progress as a
 * notification. It never starts or resumes a batch: after a process death it finds no batch and ends.
 */
class CompressionWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val runner = CompressionRunner.active ?: return Result.success()
        runner.progress.takeWhile { it.running }.collect { progress ->
            try {
                setForeground(foregroundInfo(applicationContext, progress))
            } catch (e: IllegalStateException) {
                // The system refused the foreground service; the batch goes on while the app is on screen.
                Log.w(TAG, "No foreground service for the compression batch", e)
            }
        }
        return Result.success()
    }

    /** Below API 31 an expedited job runs as a foreground service and asks for this first. */
    override suspend fun getForegroundInfo(): ForegroundInfo =
        foregroundInfo(applicationContext, CompressionRunner.active?.progress?.value ?: CompressionProgress())

    companion object {
        const val WORK_NAME = "compression-batch"
        const val CHANNEL_ID = "compression"
        private const val NOTIFICATION_ID = 33
        private const val TAG = "CompressionWorker"

        /**
         * The foreground service type, in one place. SP10 (tb34): `mediaProcessing` does not exist before API 35, and
         * starting with it throws `InvalidForegroundServiceTypeException`. API 34 and below use `dataSync`. The
         * manifest declares both.
         */
        @SuppressLint("InlinedApi") // Both constants are plain ints; the API check picks the one the OS knows.
        val SERVICE_TYPE: Int =
            if (Build.VERSION.SDK_INT >= 35) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING
            else ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC

        /** Call only while the app is on screen: a foreground service cannot start from the background. */
        fun enqueue(workManager: WorkManager) {
            workManager.enqueueUniqueWork(
                WORK_NAME,
                ExistingWorkPolicy.KEEP,
                OneTimeWorkRequestBuilder<CompressionWorker>().setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST).build(),
            )
        }

        internal fun foregroundInfo(context: Context, progress: CompressionProgress) =
            ForegroundInfo(NOTIFICATION_ID, notification(context, progress), SERVICE_TYPE)

        internal fun notification(context: Context, progress: CompressionProgress): Notification {
            NotificationManagerCompat.from(context).createNotificationChannel(
                NotificationChannelCompat.Builder(CHANNEL_ID, NotificationManagerCompat.IMPORTANCE_LOW)
                    .setName(context.getString(R.string.work_compression_channel))
                    .build(),
            )
            val title = if (progress.mediaType == CompressionMediaType.Video) R.string.compressing_videos else R.string.compressing_photos
            val open = context.packageManager.getLaunchIntentForPackage(context.packageName)
                ?.let { PendingIntent.getActivity(context, 0, it, PendingIntent.FLAG_IMMUTABLE) }
            return NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_photo_size_select_large)
                .setContentTitle(context.getString(title))
                .setContentText(stepText(context, progress))
                .setProgress(progress.total, progress.done, false)
                .setContentIntent(open)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setSilent(true)
                .build()
        }

        /**
         * "Step 1 of 2 · Saving copy n of N", then "Step 2 of 2 · Confirm to move the originals to trash". Copy only
         * has no step 2: "Saving copy n of N".
         */
        fun stepText(context: Context, progress: CompressionProgress): String {
            val n = minOf(progress.done + 1, progress.total)
            return when {
                progress.phase == CompressionProgress.Phase.Confirming ->
                    context.getString(R.string.platform_step_2_of_2_confirm_in_the_ios_alert_to_delete_the_originals)
                progress.replaceOriginals -> context.getString(R.string.step_1_of_2_saving_copy_n_of_n, n, progress.total)
                else -> context.getString(R.string.work_saving_copy_n_of_n, n, progress.total)
            }
        }
    }
}
