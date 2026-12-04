package com.sakshammittal.tidybyte.core.data.api

import com.sakshammittal.tidybyte.core.media.api.CleanupTool
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.KSerializer

/** A saved value and when it was saved (epoch ms). */
data class Saved<T>(val value: T, val savedAt: Long)

/**
 * Runs Cleanup scans in `AppContainer.appScope`, so a scan outlives its screen, and saves results through
 * `SavedScanStore`. A [stamp] names the settings a result was made with; another stamp reads as "no result".
 * Under partial access nothing is restored.
 */
interface ScanRepository {
    /** Progress 0-1 of the running tools only. */
    val progress: StateFlow<Map<CleanupTool, Float>>

    /** "12 found" badges. Scan counts expire on a library change; derived counts survive. */
    val counts: StateFlow<Map<CleanupTool, Int>>

    /** The last failure of each tool's scan. Cleared when the tool starts again. */
    val errors: StateFlow<Map<CleanupTool, Throwable>>

    /** Starts or restarts [tool]'s scan. The block's return value is saved as the result. */
    fun <R, C> start(
        tool: CleanupTool,
        stamp: String,
        result: KSerializer<R>,
        checkpoint: KSerializer<C>,
        block: suspend ScanRun<C>.() -> R,
    )

    fun cancel(tool: CleanupTool, dropCheckpoint: Boolean = false)

    /** The saved result for [stamp]; null while there is none. */
    fun <R> result(tool: CleanupTool, stamp: String, serializer: KSerializer<R>): Flow<Saved<R>?>

    /** Writes the newest checkpoint of every running scan now. Call it when the app goes to the background. */
    suspend fun flush()

    /** A derived count, for example from a saved result. It never expires. A scan counts with [ScanRun.recordCount]. */
    fun recordCount(tool: CleanupTool, count: Int)
}

/** The scope a scan block runs in. Throttles progress to 1 % steps and checkpoints to one write per 10 s. */
interface ScanRun<C> {
    /** The last checkpoint of an interrupted run with the same stamp, or null. */
    val resumeFrom: C?

    suspend fun progress(fraction: Float)

    suspend fun checkpoint(state: C)

    /** This run's count. Dropped if the library changed since the run started; expires on the next library change. */
    fun recordCount(count: Int)
}
