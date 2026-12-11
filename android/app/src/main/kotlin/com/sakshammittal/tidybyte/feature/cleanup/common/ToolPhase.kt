package com.sakshammittal.tidybyte.feature.cleanup.common

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.sakshammittal.tidybyte.core.data.api.ScanRepository
import com.sakshammittal.tidybyte.core.media.api.CleanupTool
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/** What a tool screen shows (iOS `CleanupToolScaffold` states, PRD §3.0). */
sealed interface ToolPhase {
    /** The saved result is not read yet. Shows nothing, so a saved result never flashes the explainer. */
    data object Loading : ToolPhase

    /** No result: the explainer and Start Scan. */
    data object Idle : ToolPhase

    data class Scanning(val progress: Float) : ToolPhase

    data class Failed(val error: Throwable) : ToolPhase

    /** A finished scan that found nothing. */
    data object Empty : ToolPhase

    data object Results : ToolPhase

    companion object {
        /**
         * [progress]: the running scan's fraction, null when none runs. [counted]: false until the saved result was read.
         * [resultCount]: null when there is no saved result.
         */
        fun of(progress: Float?, error: Throwable?, counted: Boolean, resultCount: Int?): ToolPhase = when {
            progress != null -> Scanning(progress)
            error != null -> Failed(error)
            !counted -> Loading
            resultCount == null -> Idle
            resultCount == 0 -> Empty
            else -> Results
        }
    }
}

/** A result count that was read: [count] null = no saved result. */
private class Counted(val count: Int?)

/**
 * The [tool]'s phase from [ScanRepository.progress] and [ScanRepository.errors], and [resultCount]: the number of items
 * or groups in the saved result, null while there is none. Remember the flow, or each recomposition restarts it:
 * `remember { scans.result(tool, stamp, serializer).map { it?.value?.size } }`.
 */
@Composable
fun rememberToolPhase(scans: ScanRepository, tool: CleanupTool, resultCount: Flow<Int?>): ToolPhase {
    val progress by scans.progress.collectAsStateWithLifecycle()
    val errors by scans.errors.collectAsStateWithLifecycle()
    val counted by remember(resultCount) { resultCount.map(::Counted) }.collectAsStateWithLifecycle(null)
    return ToolPhase.of(progress[tool], errors[tool], counted != null, counted?.count)
}
