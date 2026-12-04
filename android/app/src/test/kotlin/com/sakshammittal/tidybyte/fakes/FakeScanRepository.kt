package com.sakshammittal.tidybyte.fakes

import com.sakshammittal.tidybyte.core.data.api.Saved
import com.sakshammittal.tidybyte.core.data.api.ScanRepository
import com.sakshammittal.tidybyte.core.data.api.ScanRun
import com.sakshammittal.tidybyte.core.media.api.CleanupTool
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.serialization.KSerializer

/**
 * Runs scans in [scope] and keeps results and checkpoints in memory, per tool and stamp. No throttling, and
 * [flush] has nothing to write. Call [libraryChanged] to expire scan counts.
 */
class FakeScanRepository(private val scope: CoroutineScope, private val nowMs: () -> Long = { 0L }) : ScanRepository {
    private val results = MutableStateFlow<Map<Pair<CleanupTool, String>, Saved<Any?>>>(emptyMap())
    private val checkpoints = mutableMapOf<Pair<CleanupTool, String>, Any?>()
    private val jobs = mutableMapOf<CleanupTool, Job>()
    private val progressFlow = MutableStateFlow<Map<CleanupTool, Float>>(emptyMap())
    private val countFlow = MutableStateFlow<Map<CleanupTool, Int>>(emptyMap())
    private val scanCounted = mutableSetOf<CleanupTool>()
    private var generation = 0
    private val errorFlow = MutableStateFlow<Map<CleanupTool, Throwable>>(emptyMap())

    override val progress: StateFlow<Map<CleanupTool, Float>> = progressFlow
    override val counts: StateFlow<Map<CleanupTool, Int>> = countFlow
    override val errors: StateFlow<Map<CleanupTool, Throwable>> = errorFlow

    /** A library change: scan counts expire, derived counts stay, and a running scan's count is dropped. */
    fun libraryChanged() {
        generation++
        countFlow.value -= scanCounted
        scanCounted.clear()
    }

    override fun <R, C> start(
        tool: CleanupTool,
        stamp: String,
        result: KSerializer<R>,
        checkpoint: KSerializer<C>,
        block: suspend ScanRun<C>.() -> R,
    ) {
        jobs.remove(tool)?.cancel()
        errorFlow.value -= tool
        val id = tool to stamp
        val startedIn = generation
        jobs[tool] = scope.launch {
            progressFlow.value += tool to 0f
            try {
                @Suppress("UNCHECKED_CAST")
                val run = object : ScanRun<C> {
                    override val resumeFrom = checkpoints[id] as C?
                    override suspend fun progress(fraction: Float) {
                        progressFlow.value += tool to fraction
                    }
                    override suspend fun checkpoint(state: C) {
                        checkpoints[id] = state
                    }
                    override fun recordCount(count: Int) {
                        if (startedIn != generation) return
                        scanCounted += tool
                        countFlow.value += tool to count
                    }
                }
                val value = run.block()
                checkpoints.remove(id)
                results.value += id to Saved(value, nowMs())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                errorFlow.value += tool to e
            } finally {
                progressFlow.value -= tool
            }
        }
    }

    override fun cancel(tool: CleanupTool, dropCheckpoint: Boolean) {
        jobs.remove(tool)?.cancel()
        if (dropCheckpoint) checkpoints.keys.removeAll { it.first == tool }
    }

    @Suppress("UNCHECKED_CAST")
    override fun <R> result(tool: CleanupTool, stamp: String, serializer: KSerializer<R>): Flow<Saved<R>?> =
        results.map { it[tool to stamp] as Saved<R>? }

    override suspend fun flush() = Unit

    override fun recordCount(tool: CleanupTool, count: Int) {
        scanCounted -= tool
        countFlow.value += tool to count
    }
}
