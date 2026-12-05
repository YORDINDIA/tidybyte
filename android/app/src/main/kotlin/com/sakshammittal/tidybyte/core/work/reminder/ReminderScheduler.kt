package com.sakshammittal.tidybyte.core.work.reminder

import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import java.time.DayOfWeek
import java.time.Duration
import java.time.ZonedDateTime
import java.time.temporal.TemporalAdjusters
import java.util.concurrent.TimeUnit

/**
 * The weekly cleanup reminder (PRD §6.3, iOS `NotificationService.scheduleWeeklyReminder`): unique periodic work
 * that fires on the chosen weekday at 10:00 local time. The first run waits for the next slot, then every 7 days;
 * WorkManager drift is accepted.
 */
class ReminderScheduler(
    private val workManager: WorkManager,
    private val now: () -> ZonedDateTime = ZonedDateTime::now,
) {
    /**
     * For the Settings toggle (AND-40). [weekday] is ISO, 1 = Monday to 7 = Sunday, as `reminderWeekday` stores it.
     * Each call replaces the schedule, so a new weekday takes effect at once.
     */
    fun apply(enabled: Boolean, weekday: Int) {
        if (!enabled) {
            workManager.cancelUniqueWork(WORK_NAME)
            return
        }
        val from = now()
        val delay = Duration.between(from, nextSlot(from, weekday))
        workManager.enqueueUniquePeriodicWork(
            WORK_NAME,
            ExistingPeriodicWorkPolicy.CANCEL_AND_REENQUEUE,
            PeriodicWorkRequestBuilder<ReminderWorker>(7, TimeUnit.DAYS).setInitialDelay(delay).build(),
        )
    }

    companion object {
        const val WORK_NAME = "weekly-cleanup-reminder"
        const val HOUR = 10

        /** The first [weekday] at 10:00 strictly after [now], in the zone of [now]. Today counts while it is before 10:00. */
        fun nextSlot(now: ZonedDateTime, weekday: Int): ZonedDateTime {
            val slot = now.with(TemporalAdjusters.nextOrSame(DayOfWeek.of(weekday))).toLocalDate().atTime(HOUR, 0).atZone(now.zone)
            return if (slot.isAfter(now)) slot else slot.plusWeeks(1)
        }
    }
}
