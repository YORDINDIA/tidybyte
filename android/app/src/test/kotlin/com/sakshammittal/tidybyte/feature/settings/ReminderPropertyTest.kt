package com.sakshammittal.tidybyte.feature.settings

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sakshammittal.tidybyte.core.data.prefs.Preferences
import com.sakshammittal.tidybyte.core.media.api.AccessState
import com.sakshammittal.tidybyte.core.media.api.MediaAccess
import com.sakshammittal.tidybyte.fakes.FakeAccessRepository
import com.sakshammittal.tidybyte.fakes.forAll
import com.sakshammittal.tidybyte.fakes.testPreferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith

/**
 * 531674d: for any sequence of reminder toggles, day changes and notification grants or revocations, the stored
 * settings and the last schedule call follow one model. Turning on, or changing the day while on, is refused while
 * notifications are blocked, and a refusal changes neither the store nor the schedule. Turning off always works.
 */
@RunWith(AndroidJUnit4::class)
class ReminderPropertyTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val storeScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val preferences: Preferences by lazy { testPreferences(tmp.root, storeScope) }

    @After
    fun tearDown() = storeScope.cancel()

    private sealed interface Op {
        data class Toggle(val on: Boolean) : Op
        data class Day(val day: Int) : Op
        data class Notify(val allowed: Boolean) : Op
    }

    @Test
    fun theScheduleFollowsTheModel() {
        val access = FakeAccessRepository(AccessState(MediaAccess.Full, canManageMedia = false, canNotify = true))
        val applied = mutableListOf<Pair<Boolean, Int>>()
        val start = runBlocking { preferences.settings.first() }
        var enabled = start.cleanupRemindersEnabled
        var day = start.reminderWeekday
        var canNotify = true
        forAll(cases = 120) { random, _ ->
            val op = when (random.nextInt(3)) {
                0 -> Op.Toggle(random.nextBoolean())
                1 -> Op.Day(random.nextInt(1, 8))
                else -> Op.Notify(random.nextBoolean())
            }
            if (op is Op.Notify) {
                canNotify = op.allowed
                access.current.value = AccessState(MediaAccess.Full, canManageMedia = false, canNotify = op.allowed)
                return@forAll
            }
            // A fresh scope per step, joined before the check, so each write has landed.
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val vm = SettingsViewModel(
                preferences = preferences,
                access = access,
                resetSwipeHistory = {},
                removeSavedScans = {},
                writeSnapshot = {},
                applyReminders = { on, d -> synchronized(applied) { applied += on to d } },
                appScope = scope,
            )
            val before = applied.size
            var refused = false
            when (op) {
                is Op.Toggle -> {
                    vm.setReminders(op.on)
                    if (op.on && !canNotify) refused = true else enabled = op.on
                }
                is Op.Day -> {
                    vm.setReminderDay(op.day)
                    if (enabled && !canNotify) refused = true else day = op.day
                }
                is Op.Notify -> Unit
            }
            runBlocking { scope.coroutineContext[kotlinx.coroutines.Job]!!.children.toList().joinAll() }
            scope.cancel()

            val stored = runBlocking { preferences.settings.first() }
            assertEquals("$op enabled", enabled, stored.cleanupRemindersEnabled)
            assertEquals("$op day", day, stored.reminderWeekday)
            assertEquals("$op refusal shows the dialog", refused, vm.notificationsBlocked.value)
            val scheduled = refused.not() && (op is Op.Toggle || (op is Op.Day && enabled))
            assertEquals("$op schedule calls", before + if (scheduled) 1 else 0, applied.size)
            if (scheduled) assertEquals("$op last schedule", enabled to day, applied.last())
        }
    }
}
