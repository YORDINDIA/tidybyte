package com.sakshammittal.tidybyte.core.data.scan

import android.util.Log
import com.sakshammittal.tidybyte.core.data.api.Saved
import com.sakshammittal.tidybyte.core.data.api.ScanRepository
import com.sakshammittal.tidybyte.core.data.api.ScanRun
import com.sakshammittal.tidybyte.core.media.api.AccessRepository
import com.sakshammittal.tidybyte.core.media.api.CleanupTool
import com.sakshammittal.tidybyte.core.media.api.LibraryChangeSource
import com.sakshammittal.tidybyte.core.media.api.MediaAccess
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.KSerializer

/**
 * [ScanRepository] on [SavedScanStore] (iOS `ScanRunner`, `ScanSessionCoordinator` and `ScanResults` in
 * `Features/Cleanup/ScanSupport.swift` and `CleanupTool.swift:226-303`). Per tool, `<key>.json` holds the result
 * and `<key>.progress.json` the checkpoint, both with the stamp. A run that starts without full access reads
 * and writes no file: a scan of the selection is not a scan of the library. Its result lives in memory only.
 */
class DefaultScanRepository(
    private val appScope: CoroutineScope,
    private val store: SavedScanStore,
    private val library: LibraryChangeSource,
    private val access: AccessRepository,
    private val nowMs: () -> Long = System::currentTimeMillis,
) : ScanRepository {
    /** [epoch] is the library epoch of the run that counted, or null for a derived count, which never expires. */
    private class Count(val value: Int, val epoch: Int?)

    private class Run(val epoch: Int) {
        lateinit var job: Job

        @Volatile var dropCheckpoint = false
    }

    private val lock = Any()
    private val runs = HashMap<CleanupTool, Run>()
    private val progressFlow = MutableStateFlow<Map<CleanupTool, Float>>(emptyMap())
    private val countFlow = MutableStateFlow<Map<CleanupTool, Count>>(emptyMap())
    private val results = MutableStateFlow<Map<CleanupTool, Pair<String, Saved<*>>>>(emptyMap())

    override val progress: StateFlow<Map<CleanupTool, Float>> = progressFlow.asStateFlow()

    override val counts: StateFlow<Map<CleanupTool, Int>> =
        combine(countFlow, library.epoch) { counts, epoch ->
            counts.filterValues { it.epoch == null || it.epoch == epoch }.mapValues { it.value.value }
        }.stateIn(appScope, SharingStarted.Eagerly, emptyMap())

    override fun <R, C> start(
        tool: CleanupTool,
        stamp: String,
        result: KSerializer<R>,
        checkpoint: KSerializer<C>,
        block: suspend ScanRun<C>.() -> R,
    ) {
        val full = access.state.value.media == MediaAccess.Full
        val run = Run(library.epoch.value)
        synchronized(lock) {
            val previous = runs[tool]
            previous?.job?.cancel()
            // Atomic: a run cancelled before it starts still reaches execute, which drops or keeps its checkpoint.
            // Every read of run.job is under the lock, so none comes before this assignment.
            run.job = appScope.launch(start = CoroutineStart.ATOMIC) {
                try {
                    execute(tool, stamp, run, previous?.job, full, result, checkpoint, block)
                } finally {
                    synchronized(lock) {
                        if (runs[tool] === run) {
                            runs.remove(tool)
                            progressFlow.update { it - tool }
                        }
                    }
                }
            }
            runs[tool] = run
            progressFlow.update { it + (tool to 0f) }
        }
    }

    override fun cancel(tool: CleanupTool, dropCheckpoint: Boolean) {
        val run = synchronized(lock) {
            progressFlow.update { it - tool }
            runs[tool]
        }
        if (run != null) {
            if (dropCheckpoint) run.dropCheckpoint = true
            run.job.cancel()
        } else if (dropCheckpoint) {
            // Undispatched, so the store's first-come mutex queues this remove before the load of any later start.
            appScope.launch(start = CoroutineStart.UNDISPATCHED) { store.remove(checkpointName(tool)) }
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    override fun <R> result(tool: CleanupTool, stamp: String, serializer: KSerializer<R>): Flow<Saved<R>?> =
        combine(
            access.state.map { it.media == MediaAccess.Full }.distinctUntilChanged(),
            results.map { it[tool] }.distinctUntilChanged(),
        ) { full, latest -> full to latest }
            .mapLatest { (full, latest) ->
                @Suppress("UNCHECKED_CAST")
                latest?.takeIf { it.first == stamp }?.second as Saved<R>?
                    ?: if (full) store.load(tool.key, stamp, serializer) else null
            }

    /**
     * shortcut: the contract has no channel for a run's own count, so a call made while [tool]'s run is active
     * counts as that run's scan count: dropped when the library changed since the run started, expired on the
     * next change. Any other call is a derived count. Replace with the `ScanRun.recordCount` of the CR.
     */
    override fun recordCount(tool: CleanupTool, count: Int) {
        val runEpoch = synchronized(lock) { runs[tool]?.takeUnless { it.job.isCancelled }?.epoch }
        if (runEpoch != null && runEpoch != library.epoch.value) return
        countFlow.update { it + (tool to Count(count, runEpoch)) }
    }

    private suspend fun <R, C> execute(
        tool: CleanupTool,
        stamp: String,
        run: Run,
        previous: Job?,
        full: Boolean,
        resultSerializer: KSerializer<R>,
        checkpointSerializer: KSerializer<C>,
        block: suspend ScanRun<C>.() -> R,
    ) {
        val checkpointName = checkpointName(tool)
        var unsaved: C? = null
        suspend fun saveUnsaved() {
            unsaved?.let { store.save(checkpointName, stamp, it, checkpointSerializer, nowMs()) }
            unsaved = null
        }
        try {
            // The old run writes its checkpoint as it unwinds. Wait for it even when this run is cancelled, so
            // runs of one tool finish in start order and a later run resumes from, or drops, the newest file.
            withContext(NonCancellable) { previous?.join() }
            currentCoroutineContext().ensureActive()
            val resume = if (full) store.load(checkpointName, stamp, checkpointSerializer)?.value else null
            val scan = object : ScanRun<C> {
                override val resumeFrom: C? = resume
                private var percent = 0
                private var lastWriteMs = nowMs()

                override suspend fun progress(fraction: Float) {
                    currentCoroutineContext().ensureActive()
                    val step = (fraction.coerceIn(0f, 1f) * 100).toInt()
                    if (step == percent) return
                    percent = step
                    synchronized(lock) {
                        if (runs[tool] === run && !run.job.isCancelled) progressFlow.update { it + (tool to step / 100f) }
                    }
                }

                override suspend fun checkpoint(state: C) {
                    currentCoroutineContext().ensureActive()
                    if (!full) return
                    unsaved = state
                    if (nowMs() - lastWriteMs < CHECKPOINT_INTERVAL_MS) return
                    saveUnsaved()
                    lastWriteMs = nowMs()
                }
            }
            val value = scan.block()
            val saved = Saved(value, nowMs())
            if (full) {
                store.save(tool.key, stamp, value, resultSerializer, saved.savedAt)
                store.remove(checkpointName)
            }
            results.update { it + (tool to (stamp to saved)) }
        } catch (e: CancellationException) {
            withContext(NonCancellable) {
                if (run.dropCheckpoint) store.remove(checkpointName) else saveUnsaved()
            }
            throw e
        } catch (e: Exception) {
            // shortcut: the contract has no error channel; the run ends with no result and keeps its checkpoint, so a retry resumes. Add one with the CR.
            Log.e(TAG, "Scan of ${tool.key} failed", e)
            runCatching { saveUnsaved() }
        }
    }

    private companion object {
        const val TAG = "ScanRepository"
        const val CHECKPOINT_INTERVAL_MS = 10_000L

        fun checkpointName(tool: CleanupTool) = "${tool.key}.progress"
    }
}
