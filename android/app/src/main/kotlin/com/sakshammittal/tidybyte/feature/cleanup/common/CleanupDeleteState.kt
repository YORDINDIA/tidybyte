package com.sakshammittal.tidybyte.feature.cleanup.common

import android.content.res.Resources
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalResources
import com.sakshammittal.tidybyte.R
import com.sakshammittal.tidybyte.core.designsystem.component.DestructiveConfirmDialog
import com.sakshammittal.tidybyte.core.media.api.CleanupTool
import com.sakshammittal.tidybyte.core.media.api.MediaItem
import com.sakshammittal.tidybyte.core.media.api.MutationResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * One tool's delete (PRD §3.0): the in-app confirm, then [CleanupDeleteFlow.delete], then one snackbar. Nothing reaches
 * the trash before [confirm] (SAFE-03). Make it with [rememberCleanupDelete]; [CleanupToolScreen] shows the dialog.
 */
@Stable
class CleanupDeleteState internal constructor(
    private val flow: CleanupDeleteFlow,
    private val tool: CleanupTool,
    val snackbar: SnackbarHostState,
    private val scope: CoroutineScope,
) {
    /** The items the confirm dialog asks about; null = no dialog. */
    var pending by mutableStateOf<List<MediaItem>?>(null)
        private set

    var deleting by mutableStateOf(false)
        private set

    internal var resources: Resources? = null
    internal var onDeleted: (DeleteOutcome) -> Unit = {}
    internal var onRestored: (MutationResult) -> Unit = {}

    /** Opens the confirm dialog for [items]. */
    fun request(items: List<MediaItem>) {
        if (items.isNotEmpty() && !deleting) pending = items
    }

    /** Cancel is silent (PRD §3.0). */
    fun cancel() {
        pending = null
    }

    fun confirm() {
        val items = pending ?: return
        pending = null
        deleting = true
        scope.launch {
            val outcome = try {
                flow.delete(tool.kind, items)
            } finally {
                deleting = false
            }
            onDeleted(outcome)
            report(outcome)
        }
    }

    /** One snackbar per outcome: the problem, if any, and Restore on the credited batch only (SAFE-20). */
    private suspend fun report(outcome: DeleteOutcome) {
        val res = resources ?: return
        val requested = outcome.credited.size + outcome.failed.size
        val problem = when (outcome.message) {
            DeleteOutcome.Message.NothingDeleted -> res.getString(R.string.nothing_was_deleted)
            DeleteOutcome.Message.SomeFailed -> res.getString(
                R.string.deleted_n_of_n_items_n_couldn_t_be_deleted_try_again,
                outcome.credited.size,
                requested,
                outcome.failed.size,
            )
            DeleteOutcome.Message.Dropped -> res.getString(R.string.removed_changed_or_unavailable_photos_scan_again_to_include)
            null -> null
        }
        // A new outcome replaces the last one instead of waiting behind it.
        snackbar.currentSnackbarData?.dismiss()
        val notice = outcome.notice
        if (notice == null) {
            if (problem != null) snackbar.showSnackbar(problem, duration = SnackbarDuration.Long)
            return
        }
        val moved = res.getQuantityString(R.plurals.cleanup_moved_n_items_to_trash, notice.itemCount, notice.itemCount)
        val answer = snackbar.showSnackbar(
            problem ?: moved,
            actionLabel = res.getString(R.string.cleanup_restore),
            duration = SnackbarDuration.Long,
        )
        if (answer == SnackbarResult.ActionPerformed) onRestored(flow.restore(notice)) else flow.dismiss(notice)
    }
}

/**
 * A [CleanupDeleteState] for [tool]'s screen. [onDeleted] gets each outcome: drop `credited` and `dropped` from the
 * results and the selection; `failed` stays marked (SAFE-08, SAFE-09). [onRestored] gets the Restore result.
 */
@Composable
fun rememberCleanupDelete(
    flow: CleanupDeleteFlow,
    tool: CleanupTool,
    onDeleted: (DeleteOutcome) -> Unit,
    onRestored: (MutationResult) -> Unit = {},
    snackbar: SnackbarHostState = remember { SnackbarHostState() },
): CleanupDeleteState {
    // shortcut: the delete runs in the screen's scope, so leaving the screen mid-request cancels it (nothing is
    // credited, the snackbar is lost); move it to a ViewModel scope if Wave 3 needs it to survive recreation.
    val scope = rememberCoroutineScope()
    val state = remember(flow, tool, snackbar) { CleanupDeleteState(flow, tool, snackbar, scope) }
    val deleted by rememberUpdatedState(onDeleted)
    val restored by rememberUpdatedState(onRestored)
    state.resources = LocalResources.current
    state.onDeleted = { deleted(it) }
    state.onRestored = { restored(it) }
    return state
}

/** The in-app confirm "Delete N Items" (PRD §3.0 step 1) while [state] has pending items. */
@Composable
fun CleanupDeleteDialog(state: CleanupDeleteState) {
    val items = state.pending ?: return
    DestructiveConfirmDialog(items.size, onConfirm = state::confirm, onDismiss = state::cancel)
}
