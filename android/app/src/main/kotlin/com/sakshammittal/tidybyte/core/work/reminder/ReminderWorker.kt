package com.sakshammittal.tidybyte.core.work.reminder

import android.Manifest
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.sakshammittal.tidybyte.R
import com.sakshammittal.tidybyte.app.TidyApplication
import com.sakshammittal.tidybyte.core.media.api.MediaAccess
import com.sakshammittal.tidybyte.core.platform.Formatters
import com.sakshammittal.tidybyte.core.work.snapshot.WidgetSnapshot

/** Posts the weekly reminder. Without the notification permission it posts nothing and ends. */
class ReminderWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val container = (applicationContext as TidyApplication).container
        container.access.refresh()
        // The snapshot is written with full access only: it describes the whole library, not a selection.
        val full = container.access.state.value.media == MediaAccess.Full
        post(applicationContext, container.widgetSnapshots.load().takeIf { full })
        return Result.success()
    }

    companion object {
        const val CHANNEL_ID = "reminders"
        const val NOTIFICATION_ID = 41
        const val CLEANUP_LINK = "tidybyte://cleanup"

        /** Posts the reminder and returns true, or returns false when notifications are not allowed. */
        fun post(context: Context, snapshot: WidgetSnapshot?): Boolean {
            val manager = NotificationManagerCompat.from(context)
            val granted = Build.VERSION.SDK_INT < 33 ||
                context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
            if (!granted || !manager.areNotificationsEnabled()) return false
            manager.createNotificationChannel(
                NotificationChannelCompat.Builder(CHANNEL_ID, NotificationManagerCompat.IMPORTANCE_DEFAULT)
                    .setName(context.getString(R.string.reminders))
                    .build(),
            )
            val open = Intent(Intent.ACTION_VIEW, Uri.parse(CLEANUP_LINK)).setPackage(context.packageName)
            val text = body(context, snapshot)
            val notification = NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_auto_awesome)
                .setContentTitle(context.getString(R.string.time_for_a_photo_cleanup))
                .setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setContentIntent(PendingIntent.getActivity(context, 0, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
                .setAutoCancel(true)
                .build()
            manager.notify(NOTIFICATION_ID, notification)
            return true
        }

        /**
         * The iOS bodies (`NotificationService.reminderBody`): the last scan with its date and amounts, the
         * selected-photos variant when [limited], or the generic line when there is no snapshot or nothing in it.
         */
        // shortcut: no caller passes limited = true, because snapshots are written with full access only; pass the
        // access of the snapshot once SnapshotWriter records one under partial access.
        fun body(context: Context, snapshot: WidgetSnapshot?, limited: Boolean = false): String {
            val generic = context.getString(R.string.screenshots_and_large_files_add_up_take_a_few_minutes_to_rev)
            if (snapshot == null) return generic
            val locale = context.resources.configuration.locales[0]
            val parts = buildList {
                if (snapshot.screenshotCount > 0) add(amount(context, R.plurals.n_screenshot, snapshot.screenshotCount, snapshot.screenshotBytes))
                if (snapshot.largeFileCount > 0) add(amount(context, R.plurals.n_large_file, snapshot.largeFileCount, snapshot.largeFileBytes))
            }
            if (parts.isEmpty()) return generic
            val date = Formatters.mediumDate(snapshot.capturedAt, locale)
            val template = if (limited) R.string.last_scan_x_x_to_review_in_selected_photos else R.string.last_scan_x_x_to_review
            return context.getString(template, date, Formatters.list(parts, locale))
        }

        private fun amount(context: Context, plural: Int, count: Int, bytes: Long): String {
            val text = context.resources.getQuantityString(plural, count, count)
            return if (bytes > 0) "$text (${Formatters.fileSize(context, bytes)})" else text
        }
    }
}
