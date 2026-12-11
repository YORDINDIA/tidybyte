package com.sakshammittal.tidybyte.feature.settings

import android.util.Log
import androidx.annotation.StringRes
import androidx.datastore.preferences.core.Preferences as StorePreferences
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.sakshammittal.tidybyte.R
import com.sakshammittal.tidybyte.core.data.prefs.AppSettings
import com.sakshammittal.tidybyte.core.data.prefs.PrefKeys
import com.sakshammittal.tidybyte.core.data.prefs.Preferences
import com.sakshammittal.tidybyte.core.media.api.AccessRepository
import com.sakshammittal.tidybyte.core.media.api.AccessState
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** The writes a Settings row makes. Each one lands in [appScope], so it finishes even when the screen goes. */
interface SettingsActions {
    fun <T> write(key: StorePreferences.Key<T>, value: T)

    /** Writes the threshold, then the snapshot, because the library figures depend on it (PRD §7). */
    fun setLargeFileThreshold(megabytes: Double)

    /** Turns the weekly reminder on or off and reschedules it. Refused, with [notificationsBlocked], while notifications are blocked. */
    fun setReminders(enabled: Boolean)

    /** Stores the reminder day and reschedules the reminder when it is on. */
    fun setReminderDay(day: Int)

    /** The answer to the POST_NOTIFICATIONS request. A grant turns reminders on; a denial shows [notificationsBlocked]. */
    fun reminderPermissionAnswered(granted: Boolean)

    fun dismissNotificationsBlocked()

    fun resetSwipeSessions()

    fun clearSavedScans()
}

/** A one-line result for the snackbar. */
enum class SettingsMessage(@StringRes val text: Int) {
    SwipeSessionsCleared(R.string.swipe_sessions_cleared),
    SwipeResetFailed(R.string.settings_reset_swipe_failed),
    SavedScansCleared(R.string.saved_scans_cleared),
}

/**
 * Settings (AND-40). Reads [settings] and [permissions]; every change goes through [SettingsActions]. The reset
 * and reminder work is injected, so the test does not need Room or WorkManager.
 */
class SettingsViewModel(
    private val preferences: Preferences,
    private val access: AccessRepository,
    private val resetSwipeHistory: suspend () -> Unit,
    private val removeSavedScans: suspend () -> Unit,
    private val writeSnapshot: suspend () -> Unit,
    private val applyReminders: (enabled: Boolean, weekday: Int) -> Unit,
    private val appScope: CoroutineScope,
    private val movesQueued: Flow<Int> = flowOf(0),
) : ViewModel(), SettingsActions {
    val settings: StateFlow<AppSettings> =
        preferences.settings.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), AppSettings())

    val permissions: StateFlow<AccessState> = access.state

    private val blocked = MutableStateFlow(false)

    /** True while a reminder cannot show because notifications are blocked. Drives the "Notifications Disabled" dialog. */
    val notificationsBlocked: StateFlow<Boolean> = blocked.asStateFlow()

    private val messageFlow = MutableSharedFlow<SettingsMessage>(extraBufferCapacity = 4)
    val messages: SharedFlow<SettingsMessage> = messageFlow.asSharedFlow()

    override fun <T> write(key: StorePreferences.Key<T>, value: T) {
        appScope.launch { preferences.set(key, value) }
    }

    override fun setLargeFileThreshold(megabytes: Double) {
        appScope.launch {
            preferences.set(PrefKeys.largeFileThresholdMB, megabytes)
            writeSnapshot()
        }
    }

    override fun setReminders(enabled: Boolean) {
        appScope.launch {
            // A reminder that cannot show is never scheduled (iOS SettingsView:384-402).
            if (enabled && !access.state.value.canNotify) {
                blocked.value = true
                return@launch
            }
            preferences.set(PrefKeys.cleanupRemindersEnabled, enabled)
            applyReminders(enabled, preferences.settings.first().reminderWeekday)
        }
    }

    override fun setReminderDay(day: Int) {
        appScope.launch {
            val current = preferences.settings.first()
            if (current.cleanupRemindersEnabled && !access.state.value.canNotify) {
                blocked.value = true
                return@launch
            }
            preferences.set(PrefKeys.reminderWeekday, day)
            if (current.cleanupRemindersEnabled) applyReminders(true, day)
        }
    }

    override fun reminderPermissionAnswered(granted: Boolean) {
        access.refresh()
        if (granted) setReminders(true) else blocked.value = true
    }

    override fun dismissNotificationsBlocked() {
        blocked.value = false
    }

    override fun resetSwipeSessions() {
        appScope.launch {
            try {
                // The row is disabled while a move is queued; a move can be queued while the dialog is open.
                if (movesQueued.first() > 0) {
                    messageFlow.emit(SettingsMessage.SwipeResetFailed)
                    return@launch
                }
                resetSwipeHistory()
                messageFlow.emit(SettingsMessage.SwipeSessionsCleared)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Reset Swipe Sessions failed", e)
                messageFlow.emit(SettingsMessage.SwipeResetFailed)
            }
        }
    }

    override fun clearSavedScans() {
        appScope.launch {
            removeSavedScans()
            messageFlow.emit(SettingsMessage.SavedScansCleared)
        }
    }

    private companion object {
        const val TAG = "Settings"
    }
}
