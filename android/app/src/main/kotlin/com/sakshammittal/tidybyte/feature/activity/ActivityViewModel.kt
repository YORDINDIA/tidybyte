package com.sakshammittal.tidybyte.feature.activity

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.sakshammittal.tidybyte.core.data.api.CleanupLedger
import com.sakshammittal.tidybyte.core.data.api.LedgerEvent
import com.sakshammittal.tidybyte.core.data.api.LedgerSummary
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.scan
import kotlinx.coroutines.flow.stateIn

data class ActivityState(
    /** Null until the first read ends. */
    val summary: LedgerSummary? = null,
    /** True when the last read failed: [summary] is the last good one (PRD §5). */
    val stale: Boolean = false,
)

/** Figures that the screen reads from a [LedgerSummary]. */
object ActivityFigures {
    /** The most recent events the list shows (iOS `CleanupActivitySummary`). */
    const val RECENT_LIMIT = 25

    /** Days in the 30-day window whose net item count (cleanups minus restores) is non-zero, as iOS activeDayCount. */
    fun activeDays(summary: LedgerSummary): Int = summary.daily.count { it.itemCount != 0 }

    fun recent(summary: LedgerSummary): List<LedgerEvent> = summary.recent.take(RECENT_LIMIT)
}

/**
 * Activity and savings (AND-39, PRD §5). Reads [CleanupLedger.summary]: the ledger holds the compression journal's
 * completed rows too (COMP-01). A failed read keeps the last summary on screen.
 */
class ActivityViewModel(ledger: CleanupLedger) : ViewModel() {
    val state: StateFlow<ActivityState> = ledger.summary
        .map<LedgerSummary, LedgerSummary?> { it }
        .catch { e ->
            if (e is CancellationException) throw e
            Log.e(TAG, "Summary read failed", e)
            emit(null)
        }
        .scan(ActivityState()) { cached, fresh ->
            if (fresh != null) ActivityState(summary = fresh) else cached.copy(stale = true)
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ActivityState())

    private companion object {
        const val TAG = "Activity"
    }
}
