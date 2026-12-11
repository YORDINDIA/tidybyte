package com.sakshammittal.tidybyte.feature.settings

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sakshammittal.tidybyte.core.data.prefs.AppSettings
import com.sakshammittal.tidybyte.core.data.prefs.PrefKeys
import com.sakshammittal.tidybyte.core.data.prefs.Preferences
import com.sakshammittal.tidybyte.core.media.api.AccessState
import com.sakshammittal.tidybyte.core.media.api.BlurSensitivity
import com.sakshammittal.tidybyte.core.media.api.CategorySensitivity
import com.sakshammittal.tidybyte.core.media.api.MediaAccess
import com.sakshammittal.tidybyte.core.media.api.SwipeFilter
import com.sakshammittal.tidybyte.core.media.api.deckKey
import com.sakshammittal.tidybyte.fakes.FakeAccessRepository
import com.sakshammittal.tidybyte.fakes.testPreferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith

/**
 * AND-40 (PRD §6.1): each row writes its own key, a threshold change writes the snapshot, the reminder schedule
 * follows the toggle and the day, and Reset and Clear report what they did. The confirm dialogs are in the render test.
 */
@RunWith(AndroidJUnit4::class)
class SettingsTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val preferences: Preferences by lazy { testPreferences(tmp.root, appScope) }
    private val applied = mutableListOf<Pair<Boolean, Int>>()
    private var snapshotWrites = 0
    private var swipeResets = 0
    private var scanClears = 0
    private var resetFails = false
    private val messages = mutableListOf<SettingsMessage>()

    @After
    fun tearDown() = appScope.cancel()

    private fun fakeAccess(canNotify: Boolean) =
        FakeAccessRepository(AccessState(MediaAccess.Full, canManageMedia = false, canNotify = canNotify))

    private fun viewModel(
        access: FakeAccessRepository = fakeAccess(canNotify = true),
        movesQueued: Int = 0,
    ): SettingsViewModel = SettingsViewModel(
        preferences = preferences,
        access = access,
        resetSwipeHistory = {
            swipeResets++
            if (resetFails) error("db closed")
        },
        removeSavedScans = { scanClears++ },
        writeSnapshot = { snapshotWrites++ },
        applyReminders = { enabled, day -> applied += enabled to day },
        appScope = appScope,
        movesQueued = flowOf(movesQueued),
    ).also { vm -> appScope.launch { vm.messages.collect { messages += it } } }

    private fun settings(): AppSettings = runBlocking { preferences.settings.first() }

    /** Writes run on [appScope]: poll until the store shows the value. */
    private fun until(check: () -> Boolean) {
        val end = System.currentTimeMillis() + 5_000
        while (!check()) {
            check(System.currentTimeMillis() < end) { "Timed out" }
            Thread.sleep(5)
        }
    }

    @Test
    fun rowsWriteTheirKeys() {
        val vm = viewModel()
        vm.write(PrefKeys.hapticsEnabled, false)
        vm.write(PrefKeys.reduceSwipeMotion, true)
        vm.write(PrefKeys.appAppearancePreference, "dark")
        vm.write(PrefKeys.defaultSwipeFilter, SwipeFilter.AllMedia.deckKey!!)
        vm.write(PrefKeys.blurSensitivity, BlurSensitivity.High.name)
        vm.write(PrefKeys.smartCategorySensitivity, CategorySensitivity.Broad.name)
        vm.write(PrefKeys.similarPhotoTimeWindow, 12.0)
        vm.write(PrefKeys.defaultCompressionPreset, "720p")
        vm.write(PrefKeys.defaultPhotoCompressionPreset, "space")
        vm.write(PrefKeys.deletePhotoOriginalsAfterCompression, false)

        // The writes run in parallel: wait for every one of them before reading.
        until {
            with(settings()) {
                !hapticsEnabled && reduceSwipeMotion == true && appAppearancePreference == "dark" &&
                    defaultSwipeFilter == SwipeFilter.AllMedia && blurSensitivity == BlurSensitivity.High &&
                    smartCategorySensitivity == CategorySensitivity.Broad && similarPhotoTimeWindow == 12.0 &&
                    defaultCompressionPreset == "720p" && defaultPhotoCompressionPreset == "space" &&
                    !deletePhotoOriginalsAfterCompression
            }
        }
        val s = settings()
        assertEquals(false, s.hapticsEnabled)
        assertEquals(true, s.reduceSwipeMotion)
        assertEquals("dark", s.appAppearancePreference)
        assertEquals(SwipeFilter.AllMedia, s.defaultSwipeFilter)
        assertEquals(BlurSensitivity.High, s.blurSensitivity)
        assertEquals(CategorySensitivity.Broad, s.smartCategorySensitivity)
        assertEquals(12.0, s.similarPhotoTimeWindow, 0.0)
        assertEquals("720p", s.defaultCompressionPreset)
        assertEquals("space", s.defaultPhotoCompressionPreset)
        assertEquals(false, s.deletePhotoOriginalsAfterCompression)
    }

    @Test
    fun thresholdChangeWritesTheValueAndASnapshot() {
        viewModel().setLargeFileThreshold(50.0)
        until { settings().largeFileThresholdMB == 50.0 && snapshotWrites == 1 }
        assertEquals(50.0, settings().largeFileThresholdMB, 0.0)
        assertEquals(1, snapshotWrites)
    }

    @Test
    fun reminderOnSchedulesTheStoredDay() {
        val vm = viewModel()
        vm.write(PrefKeys.reminderWeekday, 3)
        until { settings().reminderWeekday == 3 }
        vm.setReminders(true)
        until { applied.isNotEmpty() }
        assertEquals(listOf(true to 3), applied)
        assertEquals(true, settings().cleanupRemindersEnabled)
    }

    @Test
    fun reminderOffCancelsWithTheDayKept() {
        val vm = viewModel()
        vm.setReminders(true)
        until { applied.size == 1 }
        vm.setReminders(false)
        until { applied.size == 2 }
        assertEquals(false to settings().reminderWeekday, applied.last())
        assertEquals(false, settings().cleanupRemindersEnabled)
    }

    @Test
    fun dayChangeRescheduleOnlyWhenOn() {
        val vm = viewModel()
        vm.setReminderDay(5)
        until { settings().reminderWeekday == 5 }
        assertTrue("off: nothing scheduled", applied.isEmpty())

        vm.setReminders(true)
        until { applied.size == 1 }
        vm.setReminderDay(6)
        until { applied.size == 2 }
        assertEquals(listOf(true to 5, true to 6), applied)
    }

    @Test
    fun resetClearsTheHistoryAndSaysSo() {
        viewModel().resetSwipeSessions()
        until { messages.isNotEmpty() }
        assertEquals(1, swipeResets)
        assertEquals(listOf(SettingsMessage.SwipeSessionsCleared), messages)
    }

    @Test
    fun resetFailureSaysSoAndDoesNotCrash() {
        resetFails = true
        viewModel().resetSwipeSessions()
        until { messages.isNotEmpty() }
        assertEquals(listOf(SettingsMessage.SwipeResetFailed), messages)
    }

    /** PRD §2.8, §6.1: a move queued while the confirm dialog was open still blocks the reset. */
    @Test
    fun resetIsRefusedWhileAMoveIsQueued() {
        viewModel(movesQueued = 1).resetSwipeSessions()
        until { messages.isNotEmpty() }
        assertEquals(0, swipeResets)
        assertEquals(listOf(SettingsMessage.SwipeResetFailed), messages)
    }

    @Test
    fun clearSavedScansRemovesThemAndSaysSo() {
        viewModel().clearSavedScans()
        until { messages.isNotEmpty() }
        assertEquals(1, scanClears)
        assertEquals(listOf(SettingsMessage.SavedScansCleared), messages)
    }

    @Test
    fun reminderWithoutPermissionIsRefusedAndNothingIsScheduled() {
        val vm = viewModel(fakeAccess(canNotify = false))
        vm.setReminders(true)
        until { vm.notificationsBlocked.value }
        assertEquals(false, settings().cleanupRemindersEnabled)
        assertTrue("nothing scheduled", applied.isEmpty())
    }

    @Test
    fun aDenialKeepsRemindersOffAndShowsWhy() {
        val vm = viewModel(fakeAccess(canNotify = false))
        vm.reminderPermissionAnswered(granted = false)
        until { vm.notificationsBlocked.value }
        assertEquals(false, settings().cleanupRemindersEnabled)
        assertTrue("nothing scheduled", applied.isEmpty())
        vm.dismissNotificationsBlocked()
        assertFalse(vm.notificationsBlocked.value)
    }

    @Test
    fun aGrantTurnsRemindersOnAndSchedulesTheStoredDay() {
        val access = fakeAccess(canNotify = false)
        val vm = viewModel(access)
        vm.write(PrefKeys.reminderWeekday, 2)
        until { settings().reminderWeekday == 2 }
        access.current.value = AccessState(MediaAccess.Full, canManageMedia = false, canNotify = true)
        vm.reminderPermissionAnswered(granted = true)
        until { applied.isNotEmpty() }
        assertEquals(listOf(true to 2), applied)
        assertEquals(true, settings().cleanupRemindersEnabled)
        assertFalse(vm.notificationsBlocked.value)
    }

    @Test
    fun aDayChangeIsRefusedWhenPermissionWasRevokedWhileOn() {
        val access = fakeAccess(canNotify = true)
        val vm = viewModel(access)
        vm.setReminders(true)
        until { applied.size == 1 }
        val day = settings().reminderWeekday
        access.current.value = AccessState(MediaAccess.Full, canManageMedia = false, canNotify = false)
        vm.setReminderDay((day + 1) % 7)
        until { vm.notificationsBlocked.value }
        assertEquals("the day is not stored", day, settings().reminderWeekday)
        assertEquals("no reschedule", 1, applied.size)
    }
}
