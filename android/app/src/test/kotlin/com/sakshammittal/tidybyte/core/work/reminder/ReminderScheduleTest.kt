package com.sakshammittal.tidybyte.core.work.reminder

import android.Manifest
import android.app.NotificationManager
import androidx.core.app.NotificationCompat
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.Configuration
import androidx.work.ListenableWorker
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.testing.WorkManagerTestInitHelper
import com.sakshammittal.tidybyte.R
import com.sakshammittal.tidybyte.app.TidyApplication
import com.sakshammittal.tidybyte.core.platform.Formatters
import com.sakshammittal.tidybyte.core.work.snapshot.WidgetSnapshot
import java.time.Duration
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

/** AND-41: the 10:00 slot, the unique periodic work, the permission gate, and each iOS body. */
@RunWith(AndroidJUnit4::class)
class ReminderScheduleTest {
    private val app = ApplicationProvider.getApplicationContext<TidyApplication>()
    private val zone = ZoneId.of("Europe/Berlin")

    /** Wednesday 2 December 2026 at [hour]:[minute], Berlin time. */
    private fun wednesday(hour: Int, minute: Int = 0) = ZonedDateTime.of(2026, 12, 2, hour, minute, 0, 0, zone)

    private fun slot(day: Int) = ZonedDateTime.of(2026, 12, day, 10, 0, 0, 0, zone)

    @Test
    fun theNextSlotIsTheFirst10AmOfTheWeekdayAfterNow() {
        // ISO weekdays: 1 = Monday 7 Dec ... 3 = Wednesday (today) ... 7 = Sunday 6 Dec.
        val after = mapOf(1 to slot(7), 2 to slot(8), 3 to slot(9), 4 to slot(3), 5 to slot(4), 6 to slot(5), 7 to slot(6))
        for ((weekday, expected) in after) {
            assertEquals("weekday $weekday at 10:01", expected, ReminderScheduler.nextSlot(wednesday(10, 1), weekday))
        }
        assertEquals("Today before 10:00", slot(2), ReminderScheduler.nextSlot(wednesday(9, 59), 3))
        assertEquals("Today at 10:00 is gone", slot(9), ReminderScheduler.nextSlot(wednesday(10), 3))
        // 29 March 2026: Berlin moves to summer time on the Sunday; the slot stays at 10:00 local.
        val beforeDst = ZonedDateTime.of(2026, 3, 27, 12, 0, 0, 0, zone)
        assertEquals(ZonedDateTime.of(2026, 3, 29, 10, 0, 0, 0, zone), ReminderScheduler.nextSlot(beforeDst, 7))
    }

    @Test
    fun applySchedulesOneUniqueWeeklyWorkAndCancelsItWhenDisabled() {
        WorkManagerTestInitHelper.initializeTestWorkManager(app, Configuration.Builder().setExecutor(SynchronousExecutor()).build())
        val workManager = WorkManager.getInstance(app)
        fun infos() = workManager.getWorkInfosForUniqueWork(ReminderScheduler.WORK_NAME).get()
        val scheduler = ReminderScheduler(workManager) { wednesday(9) }

        scheduler.apply(enabled = true, weekday = 5)
        scheduler.apply(enabled = true, weekday = 3)
        val info = infos().single { it.state == WorkInfo.State.ENQUEUED }
        assertEquals(Duration.ofHours(1).toMillis(), info.initialDelayMillis)
        assertEquals(TimeUnit.DAYS.toMillis(7), info.periodicityInfo!!.repeatIntervalMillis)
        assertEquals("The weekday change replaced the first schedule", 1, infos().count { it.state == WorkInfo.State.ENQUEUED })

        scheduler.apply(enabled = false, weekday = 3)
        assertTrue(infos().all { it.state == WorkInfo.State.CANCELLED })
    }

    @Test
    fun nothingIsPostedWithoutThePermission() = runBlocking {
        val manager = shadowOf(app.getSystemService(NotificationManager::class.java))
        shadowOf(app).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
        assertFalse(ReminderWorker.post(app, null))
        assertEquals(ListenableWorker.Result.success(), TestListenableWorkerBuilder<ReminderWorker>(app).build().doWork())
        assertEquals(0, manager.allNotifications.size)

        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        manager.setNotificationsEnabled(false)
        assertFalse(ReminderWorker.post(app, null))
        assertEquals(0, manager.allNotifications.size)
    }

    @Test
    fun theReminderOpensCleanup() = runBlocking {
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        // No media access: the snapshot is not used, so the generic body shows.
        assertEquals(ListenableWorker.Result.success(), TestListenableWorkerBuilder<ReminderWorker>(app).build().doWork())
        val manager = shadowOf(app.getSystemService(NotificationManager::class.java))
        val posted = manager.allNotifications.single()
        assertEquals(app.getString(R.string.time_for_a_photo_cleanup), posted.extras.getCharSequence(NotificationCompat.EXTRA_TITLE).toString())
        assertEquals(ReminderWorker.body(app, null), posted.extras.getCharSequence(NotificationCompat.EXTRA_TEXT).toString())
        val channel = app.getSystemService(NotificationManager::class.java).getNotificationChannel(ReminderWorker.CHANNEL_ID)
        assertEquals(app.getString(R.string.reminders), channel.name)
        val intent = shadowOf(posted.contentIntent).savedIntent
        assertEquals(ReminderWorker.CLEANUP_LINK, intent.dataString)
        assertEquals(app.packageName, intent.`package`)
    }

    @Test
    fun eachBody() {
        val generic = app.getString(R.string.screenshots_and_large_files_add_up_take_a_few_minutes_to_rev)
        val at = wednesday(9).toInstant().toEpochMilli()
        fun snapshot(shots: Int, shotBytes: Long, large: Int, largeBytes: Long) =
            WidgetSnapshot(at, 0, 0, shots, shotBytes, large, largeBytes, 0, 0, 0)
        val date = Formatters.mediumDate(at, Locale.US)
        val size = { bytes: Long -> Formatters.fileSize(app, bytes) }

        assertEquals(generic, ReminderWorker.body(app, null))
        assertEquals(generic, ReminderWorker.body(app, snapshot(0, 0, 0, 0)))
        assertEquals("Last scan, $date: 1 screenshot (${size(2_000_000)}) to review.", ReminderWorker.body(app, snapshot(1, 2_000_000, 0, 0)))
        assertEquals("Last scan, $date: 3 large files to review.", ReminderWorker.body(app, snapshot(0, 0, 3, 0)))
        assertEquals(
            "Last scan, $date: 12 screenshots (${size(5_000_000)}) and 2 large files (${size(900_000_000)}) to review.",
            ReminderWorker.body(app, snapshot(12, 5_000_000, 2, 900_000_000)),
        )
        assertEquals(
            "Last scan, $date: 1 large file (${size(60_000_000)}) to review in selected photos.",
            ReminderWorker.body(app, snapshot(0, 0, 1, 60_000_000), limited = true),
        )
    }
}
