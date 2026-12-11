package com.sakshammittal.tidybyte.feature.cleanup.common

import android.content.res.Resources
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalResources
import com.sakshammittal.tidybyte.R
import com.sakshammittal.tidybyte.core.data.api.DeletionNotice
import com.sakshammittal.tidybyte.core.designsystem.component.DestructiveConfirmDialog
import com.sakshammittal.tidybyte.core.media.api.CleanupTool
import com.sakshammittal.tidybyte.core.media.api.MediaItem
import com.sakshammittal.tidybyte.core.media.api.MutationResult
import com.sakshammittal.tidybyte.core.media.delete.CleanupDeleteFlow
import com.sakshammittal.tidybyte.core.media.delete.DeleteOutcome
import com.sakshammittal.tidybyte.core.media.delete.kind
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * One tool's delete (PRD §3.0): the in-app confirm, then [CleanupDeleteFlow.delete], then one snackbar. Nothing reaches
 * the trash before [confirm] (SAFE-03).
 *
 * The tool's ViewModel owns it, so [pending], [deleting] and [outcome] survive recreation. [scope] is
 * `AppContainer.appScope` (the `MediaMutations` contract): a rotation during the system dialog does not cancel the
 * request, and the ledger credits what was trashed. [onDeleted] and [onRestored] run in [scope]. [onDeleted] gets each
 * outcome: drop `credited` and `dropped` from the results and the selection; `failed` stays marked (SAFE-08, SAFE-09).
 * Show it with [CleanupDeleteEffects].
 */
@Stable
class CleanupDeleteState(
    private val flow: CleanupDeleteFlow,
    private val tool: CleanupTool,
    private val scope: CoroutineScope,
    private val onDeleted: (DeleteOutcome) -> Unit = {},
    private val onRestored: (MutationResult) -> Unit = {},
    /** Restore was tapped; runs on the caller's thread before the restore starts. */
    private val onRestore: () -> Unit = {},
) {
    /** The items the confirm dialog asks about; null = no dialog. */
    var pending by mutableStateOf<List<MediaItem>?>(null)
        private set

    var deleting by mutableStateOf(false)
        private set

    /** The last outcome that no screen has shown yet. */
    var outcome by mutableStateOf<DeleteOutcome?>(null)
        private set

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
            try {
                val result = try {
                    flow.delete(tool.kind, items)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // The flow keeps trash and ledger errors in its outcome, so this failed before the trash request:
                    // nothing was trashed, and every item stays marked (SAFE-09). [scope] has no handler to catch it.
                    DeleteOutcome(emptyList(), emptySet(), items.mapTo(HashSet()) { it.key }, declined = false, error = e, notice = null)
                }
                onDeleted(result)
                outcome = result
            } finally {
                deleting = false
            }
        }
    }

    /** The screen showed [shown]. A newer outcome stays for the next screen. */
    fun consume(shown: DeleteOutcome) {
        if (outcome === shown) outcome = null
    }

    /** The snackbar's Restore: that batch only (SAFE-20). */
    fun restore(notice: DeletionNotice) {
        onRestore()
        scope.launch {
            val result = try {
                flow.restore(notice)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                MutationResult(notice.restoreItems.mapTo(HashSet()) { it.key }, emptySet(), declined = false, error = e)
            }
            onRestored(result)
        }
    }

    /** The snackbar went away without Restore. */
    fun dismiss(notice: DeletionNotice) = flow.dismiss(notice)
}

/**
 * The confirm dialog and the outcome snackbar of [state] on this screen. An outcome is consumed only after its
 * snackbar is answered or times out, so a snackbar cut off by a rotation shows again on the new screen.
 */
@Composable
fun CleanupDeleteEffects(state: CleanupDeleteState, snackbar: SnackbarHostState) {
    state.pending?.let { DestructiveConfirmDialog(it.size, onConfirm = state::confirm, onDismiss = state::cancel) }
    val resources = LocalResources.current
    val outcome = state.outcome
    LaunchedEffect(outcome) {
        if (outcome == null) return@LaunchedEffect
        // A new outcome replaces any other snackbar instead of waiting behind it.
        snackbar.currentSnackbarData?.dismiss()
        val problem = problem(resources, outcome)
        val notice = outcome.notice
        if (notice == null) {
            if (problem != null) snackbar.showSnackbar(problem, duration = SnackbarDuration.Long)
            state.consume(outcome)
            return@LaunchedEffect
        }
        val moved = resources.getQuantityString(R.plurals.cleanup_moved_n_items_to_trash, notice.itemCount, notice.itemCount)
        val answer = snackbar.showSnackbar(
            problem ?: moved,
            actionLabel = resources.getString(R.string.cleanup_restore).takeIf { notice.restoreItems.isNotEmpty() },
            duration = SnackbarDuration.Long,
        )
        state.consume(outcome)
        if (answer == SnackbarResult.ActionPerformed) state.restore(notice) else state.dismiss(notice)
    }
}

private fun problem(res: Resources, outcome: DeleteOutcome): String? = when (outcome.message) {
    DeleteOutcome.Message.NothingDeleted -> res.getString(R.string.nothing_was_deleted)
    DeleteOutcome.Message.SomeFailed -> res.getString(
        R.string.deleted_n_of_n_items_n_couldn_t_be_deleted_try_again,
        outcome.credited.size,
        outcome.credited.size + outcome.failed.size,
        outcome.failed.size,
    )
    DeleteOutcome.Message.Dropped -> res.getString(R.string.removed_changed_or_unavailable_photos_scan_again_to_include)
    null -> null
}
