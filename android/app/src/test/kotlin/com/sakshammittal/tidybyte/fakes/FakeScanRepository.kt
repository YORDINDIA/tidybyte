package com.sakshammittal.tidybyte.fakes

import com.sakshammittal.tidybyte.core.data.api.Saved
import com.sakshammittal.tidybyte.core.data.api.ScanRepository
import com.sakshammittal.tidybyte.core.data.api.ScanRun
import com.sakshammittal.tidybyte.core.media.api.CleanupTool
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.serialization.KSerializer

/** Runs scans in [scope] and keeps results and checkpoints in memory, per tool and stamp. No throttling. */
class FakeScanRepository(private val scope: CoroutineScope, private val nowMs: () -> Long = { 0L }) : ScanRepository {
    private val results = MutableStateFlow<Map<Pair<CleanupTool, String>, Saved<Any?>>>(emptyMap())
    private val checkpoints = mutableMapOf<Pair<CleanupTool, String>, Any?>()
    private val jobs = mutableMapOf<CleanupTool, Job>()
    private val progressFlow = MutableStateFlow<Map<CleanupTool, Float>>(emptyMap())
    private val countFlow = MutableStateFlow<Map<CleanupTool, Int>>(emptyMap())

    override val progress: StateFlow<Map<CleanupTool, Float>> = progressFlow
    override val counts: StateFlow<Map<CleanupTool, Int>> = countFlow

    override fun <R, C> start(
        tool: CleanupTool,
        stamp: String,
        result: KSerializer<R>,
        checkpoint: KSerializer<C>,
        block: suspend ScanRun<C>.() -> R,
    ) {
        jobs.remove(tool)?.cancel()
        val id = tool to stamp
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
                }
                val value = run.block()
                checkpoints.remove(id)
                results.value += id to Saved(value, nowMs())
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

    override fun recordCount(tool: CleanupTool, count: Int) {
        countFlow.value += tool to count
    }
}
