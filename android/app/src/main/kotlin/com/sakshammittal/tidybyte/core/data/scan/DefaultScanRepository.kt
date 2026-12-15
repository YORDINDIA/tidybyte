package com.sakshammittal.tidybyte.core.data.scan

import android.util.Log
import com.sakshammittal.tidybyte.core.data.api.Saved
import com.sakshammittal.tidybyte.core.data.api.ScanRepository
import com.sakshammittal.tidybyte.core.data.api.ScanRun
import com.sakshammittal.tidybyte.core.media.api.AccessRepository
import com.sakshammittal.tidybyte.core.media.api.CleanupTool
import com.sakshammittal.tidybyte.core.media.api.LibraryChangeSource
import com.sakshammittal.tidybyte.core.media.api.MediaAccess
import java.io.IOException
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.DelicateCoroutinesApi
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
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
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
    private class Count(val value: Int, val epoch: Int?, val scope: AccessScope)

    /** Identity changes on a permission transition, even if the same permission level is granted again. */
    private class AccessScope(val media: MediaAccess)

    private class Result(val stamp: String, val scope: AccessScope, val saved: Saved<*>)

    private class Run(val epoch: Int, val scope: AccessScope) {
        lateinit var job: Job

        @Volatile var dropCheckpoint = false

        /** Writes the run's unsaved checkpoint. Set once the run has loaded its resume state. */
        @Volatile var flush: (suspend () -> Unit)? = null
    }

    private val lock = Any()
    private val accessScopes = MutableStateFlow(AccessScope(access.state.value.media))

    private fun currentAccessScope(): AccessScope = synchronized(lock) {
        val media = access.state.value.media
        val previous = accessScopes.value
        if (media == previous.media) previous else AccessScope(media).also { accessScopes.value = it }
    }

    init {
        appScope.launch(start = CoroutineStart.UNDISPATCHED) {
            access.state.collect { currentAccessScope() }
        }
    }

    private val runs = HashMap<CleanupTool, Run>()
    private val progressFlow = MutableStateFlow<Map<CleanupTool, Float>>(emptyMap())
    private val countFlow = MutableStateFlow<Map<CleanupTool, Count>>(emptyMap())
    private val results = MutableStateFlow<Map<CleanupTool, Result>>(emptyMap())
    private val errorFlow = MutableStateFlow<Map<CleanupTool, Throwable>>(emptyMap())

    override val progress: StateFlow<Map<CleanupTool, Float>> = progressFlow.asStateFlow()
    override val errors: StateFlow<Map<CleanupTool, Throwable>> = errorFlow.asStateFlow()

    override val counts: StateFlow<Map<CleanupTool, Int>> =
        combine(countFlow, library.epoch, accessScopes) { counts, epoch, scope ->
            counts.filterValues { scope.media != MediaAccess.None && it.scope === scope && (it.epoch == null || it.epoch == epoch) }
                .mapValues { it.value.value }
        }.stateIn(appScope, SharingStarted.Eagerly, emptyMap())

    // ATOMIC guarantees checkpoint cleanup even if cancellation arrives before the first dispatch.
    @OptIn(DelicateCoroutinesApi::class)
    override fun <R, C> start(
        tool: CleanupTool,
        stamp: String,
        result: KSerializer<R>,
        checkpoint: KSerializer<C>,
        block: suspend ScanRun<C>.() -> R,
    ) {
        val run = Run(library.epoch.value, currentAccessScope())
        synchronized(lock) {
            val previous = runs[tool]
            previous?.job?.cancel()
            // Every read of run.job is under the lock, so none comes before this assignment.
            run.job = appScope.launch(start = CoroutineStart.ATOMIC) {
                try {
                    execute(tool, stamp, run, previous?.job, result, checkpoint, block)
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
            errorFlow.update { it - tool }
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
            accessScopes.onStart { currentAccessScope() },
            results.map { it[tool] }.distinctUntilChanged(),
        ) { scope, latest -> scope to latest }
            .mapLatest { (scope, latest) ->
                if (scope.media == MediaAccess.None || scope !== currentAccessScope()) return@mapLatest null
                @Suppress("UNCHECKED_CAST")
                val result = latest?.takeIf { it.stamp == stamp && it.scope === scope }?.saved as Saved<R>?
                    ?: if (scope.media == MediaAccess.Full) store.load(tool.key, stamp, serializer) else null
                result.takeIf { scope === currentAccessScope() }
            }

    override suspend fun flush() {
        for (flush in synchronized(lock) { runs.values.mapNotNull { it.flush } }) {
            // Called from onStop: a full disk loses a checkpoint, not the app.
            try {
                flush()
            } catch (e: IOException) {
                Log.e(TAG, "Checkpoint flush failed", e)
            }
        }
    }

    /**
     * Settings > Clear Saved Scans: stops every run without keeping its checkpoint, deletes the files, then forgets
     * the results, counts and errors, so every tool scans again next time.
     */
    // shortcut: not on ScanRepository, which is frozen; RootScaffold casts until a contract commit adds it there.
    suspend fun clear() {
        val jobs = synchronized(lock) {
            progressFlow.value = emptyMap()
            runs.values.map { run ->
                run.dropCheckpoint = true
                run.job.cancel()
                run.job
            }
        }
        jobs.joinAll()
        store.clear()
        synchronized(lock) {
            results.value = emptyMap()
            countFlow.value = emptyMap()
            errorFlow.value = emptyMap()
        }
    }

    override fun recordCount(tool: CleanupTool, count: Int) {
        countFlow.update { it + (tool to Count(count, null, currentAccessScope())) }
    }

    private suspend fun <R, C> execute(
        tool: CleanupTool,
        stamp: String,
        run: Run,
        previous: Job?,
        resultSerializer: KSerializer<R>,
        checkpointSerializer: KSerializer<C>,
        block: suspend ScanRun<C>.() -> R,
    ) {
        val checkpointName = checkpointName(tool)
        val full = run.scope.media == MediaAccess.Full
        fun hasSameAccess() = run.scope.media != MediaAccess.None && run.scope === currentAccessScope()
        suspend fun checkAccess() {
            currentCoroutineContext().ensureActive()
            if (!hasSameAccess()) throw CancellationException("Media access changed during scan")
        }
        // Orders this run's checkpoint writes, a flush from another coroutine, and the final save or remove.
        val files = Mutex()
        var unsaved: C? = null
        suspend fun saveUnsaved() = files.withLock {
            if (hasSameAccess()) unsaved?.let { store.save(checkpointName, stamp, it, checkpointSerializer, nowMs()) }
            unsaved = null
        }
        try {
            // The old run writes its checkpoint as it unwinds. Wait for it even when this run is cancelled, so
            // runs of one tool finish in start order and a later run resumes from, or drops, the newest file.
            withContext(NonCancellable) { previous?.join() }
            checkAccess()
            val resume = if (full) store.load(checkpointName, stamp, checkpointSerializer)?.value else null
            run.flush = { saveUnsaved() }
            val scan = object : ScanRun<C> {
                override val resumeFrom: C? = resume
                private var percent = 0
                private var lastWriteMs = nowMs()

                override suspend fun progress(fraction: Float) {
                    checkAccess()
                    val step = (fraction.coerceIn(0f, 1f) * 100).toInt()
                    if (step == percent) return
                    percent = step
                    synchronized(lock) {
                        if (runs[tool] === run && !run.job.isCancelled) progressFlow.update { it + (tool to step / 100f) }
                    }
                }

                override suspend fun checkpoint(state: C) {
                    checkAccess()
                    if (!full) return
                    files.withLock { unsaved = state }
                    if (nowMs() - lastWriteMs < CHECKPOINT_INTERVAL_MS) return
                    // A full disk loses this checkpoint, not the scan. The next try waits a full interval.
                    try {
                        saveUnsaved()
                    } catch (e: IOException) {
                        Log.e(TAG, "Checkpoint save failed", e)
                    }
                    lastWriteMs = nowMs()
                }

                override fun recordCount(count: Int) {
                    synchronized(lock) {
                        if (run.job.isCancelled || run.epoch != library.epoch.value || !hasSameAccess()) return
                        countFlow.update { it + (tool to Count(count, run.epoch, run.scope)) }
                    }
                }
            }
            val value = scan.block()
            checkAccess()
            val saved = Saved(value, nowMs())
            if (full) {
                files.withLock {
                    unsaved = null
                    // A full disk keeps the result in memory and the old checkpoint on disk.
                    try {
                        store.save(tool.key, stamp, value, resultSerializer, saved.savedAt)
                        store.remove(checkpointName)
                    } catch (e: IOException) {
                        Log.e(TAG, "Saving the ${tool.key} result failed", e)
                    }
                }
            }
            checkAccess()
            results.update { it + (tool to Result(stamp, run.scope, saved)) }
        } catch (e: CancellationException) {
            withContext(NonCancellable) {
                if (run.dropCheckpoint) {
                    files.withLock {
                        unsaved = null
                        store.remove(checkpointName)
                    }
                } else {
                    try {
                        saveUnsaved()
                    } catch (writeError: IOException) {
                        Log.e(TAG, "Checkpoint save during cancellation failed", writeError)
                    }
                }
            }
            throw e
        } catch (e: Exception) {
            // The run ends with no result and keeps its checkpoint, so a retry resumes.
            Log.e(TAG, "Scan of ${tool.key} failed", e)
            synchronized(lock) { if (runs[tool] === run && hasSameAccess()) errorFlow.update { it + (tool to e) } }
            runCatching { saveUnsaved() }
        }
    }

    private companion object {
        const val TAG = "ScanRepository"
        const val CHECKPOINT_INTERVAL_MS = 10_000L

        fun checkpointName(tool: CleanupTool) = "${tool.key}.progress"
    }
}
