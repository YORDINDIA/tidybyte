package com.sakshammittal.tidybyte.core.work.compression

import android.util.Log
import com.sakshammittal.tidybyte.core.data.db.CompressionDao
import com.sakshammittal.tidybyte.core.data.db.CompressionMediaType
import com.sakshammittal.tidybyte.core.data.db.CompressionOutcome
import com.sakshammittal.tidybyte.core.data.db.CompressionOutcome.Completed
import com.sakshammittal.tidybyte.core.data.db.CompressionOutcome.Failed
import com.sakshammittal.tidybyte.core.data.db.CompressionOutcome.Kept
import com.sakshammittal.tidybyte.core.data.db.CompressionOutcome.Pending
import com.sakshammittal.tidybyte.core.data.db.CompressionRecord
import com.sakshammittal.tidybyte.core.data.db.CompressionOutcome.Skipped
import com.sakshammittal.tidybyte.core.data.journal.CompressionJournal
import com.sakshammittal.tidybyte.core.media.api.AccessRepository
import com.sakshammittal.tidybyte.core.media.api.AssetKeyGuard
import com.sakshammittal.tidybyte.core.media.api.MediaItem
import com.sakshammittal.tidybyte.core.media.api.MediaMutations
import com.sakshammittal.tidybyte.core.media.api.MediaRepository
import com.sakshammittal.tidybyte.core.media.mutation.MediaStoreMutations
import com.sakshammittal.tidybyte.core.media.write.MediaWriter
import java.io.File
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex

/** One batch as the screens and the notification see it. */
data class CompressionProgress(
    val phase: Phase = Phase.Idle,
    /** Items in the batch, without the app's own copies. */
    val total: Int = 0,
    val replaceOriginals: Boolean = false,
    val mediaType: CompressionMediaType = CompressionMediaType.Photo,
    /** By original key. `Pending`: the copy is saved and the original waits for step 2. */
    val outcomes: Map<String, CompressionOutcome> = emptyMap(),
    /** The original key whose step 1 runs now. */
    val current: String? = null,
) {
    /** `Copying` is step 1. `Confirming` is step 2: it waits for the app on screen, then for the trash consent. */
    enum class Phase { Idle, Copying, Confirming, Done }

    val running: Boolean get() = phase == Phase.Copying || phase == Phase.Confirming

    /** Items that finished step 1. */
    val done: Int get() = outcomes.size

    fun count(outcome: CompressionOutcome): Int = outcomes.values.count { it == outcome }
}

/**
 * The shared compression engine (iOS `CompressionBatchRunner`, PRD §3.3). Step 1 saves every copy, one item at a
 * time, largest first. Step 2 asks for one trash consent for all the originals, with the app on screen. Every
 * item is journaled first, so a crash at any step leaves rows that [reconcile] settles without losing an original
 * (SAFE-11). Run one per process; the batch runs in [scope] (`appScope`), so a closed screen does not stop it.
 *
 * Step 2 trashes through [mutations] with the fingerprint check, not through `CleanupDeleteFlow`: that flow also
 * writes a ledger deletion row, and the ledger already counts each `Completed` journal row, so it would count
 * the bytes twice.
 */
class CompressionRunner(
    private val cacheDir: File,
    private val journal: CompressionJournal,
    private val records: CompressionDao,
    private val writer: MediaWriter,
    private val media: MediaRepository,
    private val guard: AssetKeyGuard,
    private val mutations: MediaMutations,
    private val access: AccessRepository,
    /** True while an activity of the app is started. */
    private val visible: StateFlow<Boolean>,
    private val freeBytes: () -> Long,
    private val scope: CoroutineScope,
    /** Compression needs a durable journal and is disabled when the app uses the database fallback. */
    private val enabled: () -> Boolean = { true },
    /** Enqueues [CompressionWorker], which keeps the process in the foreground while the batch runs. */
    private val startWorker: () -> Unit,
) {
    enum class Start { Started, NotVisible, Busy, NotEnoughSpace, DatabaseUnavailable }

    private val state = MutableStateFlow(CompressionProgress())
    val progress: StateFlow<CompressionProgress> = state.asStateFlow()

    /** Held by a batch and by the step 2 retries; [reconcile] never runs while it is held. */
    private val busy = Mutex()

    @Volatile
    private var stopping = false

    /** The encode that runs now; [stop] cancels it. */
    @Volatile
    private var encoding: Job? = null

    /** Rows closed with "Keep Both": [keptOriginals] leaves them out until the process ends. */
    private val keptBoth = mutableSetOf<Long>()

    /** The keys of every copy this app saved. Never a candidate: a copy of a copy loses quality for nothing. */
    suspend fun ownCopies(): Set<String> = ownCopies(records.history().first())

    /**
     * COMP-16: originals with a `Completed` or `Kept` row whose copy is still in the library. Never a candidate: a
     * second copy loses quality for nothing. A copy the user deleted frees its original again (iOS `idsWithLiveCopy`).
     */
    suspend fun alreadyCompressed(): Set<String> = alreadyCompressed(records.history().first())

    /** What a compression tool never lists: [ownCopies] and [alreadyCompressed], from one read of the journal. */
    suspend fun excludedKeys(): Set<String> {
        val history = records.history().first()
        return ownCopies(history) + alreadyCompressed(history)
    }

    private fun ownCopies(history: List<CompressionRecord>): Set<String> = history.mapNotNullTo(HashSet()) { it.replacementKey }

    private suspend fun alreadyCompressed(history: List<CompressionRecord>): Set<String> {
        val done = history.filter { (it.outcome == Completed || it.outcome == Kept) && it.replacementKey != null }
        val live = media.items(done.map { it.replacementKey!! }).keys
        return done.filter { it.replacementKey in live }.mapTo(HashSet()) { it.originalKey }
    }

    /**
     * Starts a batch for [items] and returns at once. Refused when the app is not on screen, when a batch or a
     * retry runs, or when free space is under 2 x the selected size (SAFE-18).
     */
    fun start(items: List<MediaItem>, encoder: Encoder, replaceOriginals: Boolean): Start {
        if (!enabled()) return Start.DatabaseUnavailable
        if (!visible.value) return Start.NotVisible
        if (!busy.tryLock()) return Start.Busy
        if (freeBytes() < 2 * items.sumOf { maxOf(0L, it.sizeBytes) }) {
            busy.unlock()
            return Start.NotEnoughSpace
        }
        stopping = false
        state.value = CompressionProgress(CompressionProgress.Phase.Copying, items.size, replaceOriginals, encoder.mediaType)
        active = this
        scope.launch {
            try {
                run(items, encoder, replaceOriginals)
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                // appScope has no handler. Rows still `Pending` settle in the next reconcile.
                Log.e(TAG, "Compression batch stopped", e)
            } finally {
                active = null
                busy.unlock()
                // A throw can skip run()'s own reset of `current`: clear it here, or its row shows an export forever.
                state.update { it.copy(phase = CompressionProgress.Phase.Done, current = null) }
            }
        }
        startWorker()
        return Start.Started
    }

    /** Cancels the current encode and saves nothing more (COMP-08). Copies already saved still go through step 2. */
    fun stop() {
        stopping = true
        encoding?.cancel()
    }

    /**
     * The kept-originals list (PRD §3.3): rows of a replace batch whose copy is saved and whose original is still
     * in the library, after a decline, a failed trash or a crash. Read it when a compression tool opens, after
     * [reconcile], and when a batch is done.
     */
    suspend fun keptOriginals(): List<CompressionRecord> {
        val closed = synchronized(keptBoth) { keptBoth.toSet() }
        val kept = records.history().first().filter { it.outcome == Kept && it.deletesOriginal && it.replacementKey != null && it.id !in closed }
        val now = media.items(kept.flatMap { listOf(it.originalKey, it.replacementKey!!) }).keys
        return kept.filter { it.originalKey in now && it.replacementKey in now }
    }

    /** "Try Again" on the kept-originals list: one more trash consent for those originals. */
    fun trashOriginals(rows: List<CompressionRecord>): Start = retry(rows) { commit(rows.map { it.id }) }

    /** "Remove Copies" on the kept-originals list: trashes the copies; their originals stay, outcome `Skipped`. */
    fun removeCopies(rows: List<CompressionRecord>): Start = retry(rows) {
        for (ids in rows.map { it.id }.distinct().chunked(MediaStoreMutations.CHUNK)) {
            val batch = ids.mapNotNull { records.get(it) }.filter { it.deletesOriginal && it.outcome == Kept }
            val now = readPairRows(batch)
            val same = guard.verify(now.values)
            val send = batch.mapNotNull { row ->
                // Don't remove a copy if its original disappeared or was replaced since the kept list loaded.
                if (row.originalKey !in same || now[row.originalKey]?.sizeBytes != row.originalSizeBytes) null
                else CompressionJournal.verifiedReplacement(row, now, same)
            }
            if (send.isEmpty()) continue
            val result = mutations.trash(send)
            batch.filter { it.replacementKey in result.affected }.forEach { finish(it.originalKey, it.id, Skipped) }
            if (result.declined || result.error != null) break
        }
    }

    /** "Keep Both" on the kept-originals list: both versions stay, and the list leaves [rows] out from now on. */
    fun keepBoth(rows: List<CompressionRecord>) {
        synchronized(keptBoth) { keptBoth += rows.map { it.id } }
        dismiss()
    }

    /** Back to idle unless a batch or retry runs (used by [keepBoth]). The journal rows are final already. */
    private fun dismiss() {
        if (!state.value.running) state.value = CompressionProgress()
    }

    /**
     * Settles the rows a crash left `Pending` (`CompressionJournal.reconcile`: full access only). Call it on launch
     * and when a compression tool opens. Does nothing while a batch runs: its live rows are `Pending` too.
     */
    suspend fun reconcile() {
        if (!busy.tryLock()) return
        try {
            journal.reconcile()
        } finally {
            busy.unlock()
        }
    }

    private suspend fun run(items: List<MediaItem>, encoder: Encoder, replace: Boolean) {
        val own = ownCopies()
        // COMP-12: largest first, key as tiebreak, the order of the list on screen.
        val queue = items.filter { it.key !in own }.sortedWith(compareByDescending<MediaItem> { it.sizeBytes }.thenBy { it.key })
        state.update { it.copy(total = queue.size) }
        val saved = mutableListOf<Long>()
        for (item in queue) {
            if (stopping) break
            state.update { it.copy(current = item.key) }
            copy(item, encoder, replace)?.let(saved::add)
        }
        state.update { it.copy(current = null) }
        if (saved.isNotEmpty()) {
            state.update { it.copy(phase = CompressionProgress.Phase.Confirming) }
            commit(saved)
        }
    }

    /** Step 1 for one item. Returns the row id of a copy saved in replace mode: it stays `Pending` until [commit]. */
    private suspend fun copy(item: MediaItem, encoder: Encoder, replace: Boolean): Long? {
        val id = try {
            journal.beginPending(item, encoder.mediaType, encoder.preset(item), replace)
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            // No row, no write: a crash from here on could not be recovered.
            state.update { it.copy(outcomes = it.outcomes + (item.key to Failed)) }
            return null
        }
        val output = try {
            File.createTempFile("compress", null, cacheDir)
        } catch (e: Exception) {
            // No temp file (cache dir gone, disk full): the item fails here, so the batch and its `current` go on.
            finish(item.key, id, Failed)
            return null
        }
        try {
            val result = try {
                coroutineScope {
                    async { encoder.encode(item, output) }.also {
                        encoding = it
                        // A stop that came before [encoding] was set found nothing to cancel.
                        if (stopping) it.cancel()
                    }.await()
                }
            } catch (e: CancellationException) {
                if (!stopping) throw e
                null
            } finally {
                encoding = null
            }
            // COMP-08: a stop before the swap saves nothing. Null: nothing to save, for example a size limit not reached.
            if (result == null || stopping) {
                finish(item.key, id, Skipped)
                return null
            }
            writer.copyMetadata(item, output, result.mimeType)
            // SAFE-10: a copy that is not smaller is never saved. An unknown size (0) is never beaten (SAFE-19).
            if (output.length() >= item.sizeBytes) {
                finish(item.key, id, Skipped)
                return null
            }
            journal.markSaveAttempted(id)
            val key = writer.save(item, output, result.mimeType)
            // The copy is in the library now: name it at once, so [ownCopies] covers it even when the read-back fails.
            journal.recordReplacementKey(id, key, output.length())
            val copy = checkNotNull(media.items(listOf(key))[key]) { "The saved copy $key is not readable" }
            journal.recordReplacement(id, copy)
            check(key != item.key && copy.sizeBytes == output.length() && writer.isReadableCopy(copy)) {
                "The saved copy cannot be verified"
            }
            if (!replace) {
                finish(item.key, id, Kept)
                return null
            }
            state.update { it.copy(outcomes = it.outcomes + (item.key to Pending)) }
            return id
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            finish(item.key, id, Failed)
            return null
        } finally {
            output.delete() // In cacheDir: the encoder's temp file, never user media.
        }
    }

    /**
     * Step 2: one trash consent for the originals of the rows [ids], with the app on screen. An original goes only
     * when its copy is present and it still matches the fingerprint stored at `beginPending` (PRD §1.1). The rest
     * stay untouched. Recheck both versions before each separate system prompt.
     */
    private suspend fun commit(ids: List<Long>) {
        var mayRequest = true
        for (chunk in ids.distinct().chunked(MediaStoreMutations.CHUNK)) {
            if (mayRequest) visible.first { it }
            val batch = chunk.mapNotNull { records.get(it) }.filter {
                it.deletesOriginal && (it.outcome == Pending || it.outcome == Kept) && it.replacementKey != null
            }
            val now = readPairRows(batch)
            val same = guard.verify(now.values)
            val goodCopies = batch.filter { row ->
                CompressionJournal.verifiedReplacement(row, now, same)?.let { writer.isReadableCopy(it) } == true
            }
            val unchanged = { row: CompressionRecord -> row.originalKey in same && now[row.originalKey]?.sizeBytes == row.originalSizeBytes }
            val send = goodCopies.filter { mayRequest && unchanged(it) }
            val result = if (send.isEmpty()) null else mutations.trash(send.map { now.getValue(it.originalKey) })
            if (result?.declined == true || result?.error != null) mayRequest = false

            val trashed = result?.affected.orEmpty()
            // MediaStore performs trash before returning; it can't make our replacement check atomic with that
            // operation. If the copy vanished while consent was open, don't record a successful swap.
            val affectedRows = send.filter { it.originalKey in trashed }
            val after = if (affectedRows.isEmpty()) emptyMap() else readPairRows(affectedRows)
            val stillSame = guard.verify(after.values)
            for (row in batch) {
                val outcome = when {
                    row.originalKey in trashed -> {
                        val copy = CompressionJournal.verifiedReplacement(row, after, stillSame)
                        if (copy != null && writer.isReadableCopy(copy)) Completed else Failed
                    }
                    // Edited elsewhere since step 1: never trashed, so it leaves the kept-originals list for good.
                    row in goodCopies && row.originalKey in now && !unchanged(row) -> {
                        journal.keepOriginal(row.id)
                        Kept
                    }
                    // The copy is saved; an original that is already gone was the user's own removal, not credited here.
                    row in goodCopies -> Kept
                    else -> Failed
                }
                finish(row.originalKey, row.id, outcome)
            }
        }
    }

    private suspend fun readPairRows(rows: List<CompressionRecord>): Map<String, MediaItem> =
        if (rows.isEmpty()) emptyMap() else media.items(rows.flatMap { listOfNotNull(it.originalKey, it.replacementKey) })

    private suspend fun finish(key: String, id: Long, outcome: CompressionOutcome) {
        journal.finalize(id, outcome)
        state.update { it.copy(outcomes = it.outcomes + (key to outcome)) }
    }

    /** Step 2 again for [rows], as its own small batch. */
    private fun retry(rows: List<CompressionRecord>, block: suspend () -> Unit): Start {
        if (!enabled()) return Start.DatabaseUnavailable
        if (!visible.value) return Start.NotVisible
        if (!busy.tryLock()) return Start.Busy
        val type = rows.firstOrNull()?.mediaType ?: CompressionMediaType.Photo
        state.value = CompressionProgress(CompressionProgress.Phase.Confirming, rows.size, replaceOriginals = true, mediaType = type)
        scope.launch {
            try {
                visible.first { it }
                block()
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                Log.e(TAG, "Step 2 retry stopped", e)
            } finally {
                busy.unlock()
                state.update { it.copy(phase = CompressionProgress.Phase.Done, current = null) }
            }
        }
        return Start.Started
    }

    companion object {
        private const val TAG = "CompressionRunner"

        /**
         * The runner whose batch runs now, for [CompressionWorker]. The worker never starts a batch: it only keeps
         * this process in the foreground. After a process death it finds null and ends.
         */
        @Volatile
        var active: CompressionRunner? = null
            private set
    }
}
