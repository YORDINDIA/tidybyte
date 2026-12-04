package com.sakshammittal.tidybyte.core.media.mutation

import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.content.IntentSender
import android.net.Uri
import android.provider.MediaStore
import android.provider.MediaStore.MediaColumns
import android.util.Log
import com.sakshammittal.tidybyte.core.data.db.MoveDao
import com.sakshammittal.tidybyte.core.data.db.MoveState
import com.sakshammittal.tidybyte.core.data.db.PendingMove
import com.sakshammittal.tidybyte.core.media.api.AccessRepository
import com.sakshammittal.tidybyte.core.media.api.AssetKeyGuard
import com.sakshammittal.tidybyte.core.media.api.MediaAccess
import com.sakshammittal.tidybyte.core.media.api.MediaItem
import com.sakshammittal.tidybyte.core.media.api.MediaMutations
import com.sakshammittal.tidybyte.core.media.api.MediaRepository
import com.sakshammittal.tidybyte.core.media.api.MutationResult
import com.sakshammittal.tidybyte.core.media.store.MEDIA_ARGS
import com.sakshammittal.tidybyte.core.media.store.MEDIA_SELECTION
import com.sakshammittal.tidybyte.core.media.store.idIn
import com.sakshammittal.tidybyte.core.media.store.keyChunks
import com.sakshammittal.tidybyte.core.media.store.queryFiles
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** The `MediaStore.create*Request` calls: a seam, so JVM tests can stand in for the system. */
internal interface MediaRequestFactory {
    fun trash(uris: List<Uri>, trashed: Boolean): IntentSender
    fun favorite(uris: List<Uri>, favorite: Boolean): IntentSender
    fun write(uris: List<Uri>): IntentSender
}

private class SystemRequests(private val resolver: ContentResolver) : MediaRequestFactory {
    override fun trash(uris: List<Uri>, trashed: Boolean) = MediaStore.createTrashRequest(resolver, uris, trashed).intentSender
    override fun favorite(uris: List<Uri>, favorite: Boolean) = MediaStore.createFavoriteRequest(resolver, uris, favorite).intentSender
    override fun write(uris: List<Uri>) = MediaStore.createWriteRequest(resolver, uris).intentSender
}

/** What the move methods need. [relocate] sets `RELATIVE_PATH` after a write grant; a seam, so JVM tests stand in for it. */
internal class MoveQueue(
    val dao: MoveDao,
    val keyGuard: AssetKeyGuard,
    val media: MediaRepository,
    val relocate: (item: MediaItem, relativePath: String) -> Unit,
)

/**
 * Trash, restore, favorite and write grants through consent requests (PRD §2.5 step 4, §4.2). Per chunk of
 * [CHUNK]: snapshot the rows, send only the rows that can change, launch the consent, re-query with
 * `MATCH_INCLUDE`, and credit only what the re-query confirms (SAFE-07). A decline stops the batch and keeps the
 * earlier chunks' credit (SAFE-08, SAFE-09). Nothing here deletes permanently (SAFE-04).
 */
class MediaStoreMutations internal constructor(
    private val context: Context,
    private val access: AccessRepository,
    private val launch: suspend (IntentSender) -> Boolean,
    private val volumes: () -> Set<String>,
    private val requests: MediaRequestFactory,
    private val queue: MoveQueue? = null,
) : MediaMutations {

    /** [launch] is `ConsentLauncher::launch`: true only on `RESULT_OK`. */
    // shortcut: this constructor has no move queue, so the move methods throw; AppContainer moves to the
    // 6-argument constructor (W2-A wiring), then delete this one.
    constructor(context: Context, access: AccessRepository, launch: suspend (IntentSender) -> Boolean) : this(
        context,
        access,
        launch,
        { MediaStore.getExternalVolumeNames(context) },
        SystemRequests(context.contentResolver),
    )

    /** With the folder-move queue (PRD §2.6). [launch] is `ConsentLauncher::launch`. */
    constructor(
        context: Context,
        access: AccessRepository,
        launch: suspend (IntentSender) -> Boolean,
        moves: MoveDao,
        keyGuard: AssetKeyGuard,
        media: MediaRepository,
    ) : this(
        context,
        access,
        launch,
        { MediaStore.getExternalVolumeNames(context) },
        SystemRequests(context.contentResolver),
        MoveQueue(moves, keyGuard, media) { item, path ->
            // SP3: after the write grant this moves the file; `_ID` stays the same.
            context.contentResolver.update(item.uri, ContentValues(1).apply { put(MediaColumns.RELATIVE_PATH, path) }, null, null)
        },
    )

    /** Session end and the banner's "Move now" can both apply; one move batch at a time. */
    private val moveLock = Mutex()

    /** Credits a key that was present and is now trashed, or now absent under full access only (SAFE-07, SAFE-17). */
    override suspend fun trash(items: Collection<MediaItem>) =
        mutate(items, send = { it.present }, request = { requests.trash(it, true) }) { after ->
            after?.trashed == true || (after == null && access.state.value.media == MediaAccess.Full)
        }

    /** Sends only the keys that are trashed now; credits those present and not trashed after (SAFE-20). */
    override suspend fun restore(items: Collection<MediaItem>) =
        mutate(items, send = { it.trashed }, request = { requests.trash(it, false) }) { it?.present == true }

    /**
     * Applies the queued moves of [sessionId], or all of them (PRD §2.6). A key whose fingerprint no longer matches,
     * or that is gone under full access, loses its row: not sent, and not in `requested`. A key this app cannot see
     * now stays queued and is not in `requested` either. A file already in its target folder is applied with no
     * request. A decline keeps the rest queued.
     */
    // shortcut: the dropped keys are not reported (MutationResult has no field for them, CR in the W2-A report);
    // MovesState counts them. Report them here once the field exists.
    override suspend fun applyPendingMoves(sessionId: String?): MutationResult = moveLock.withLock {
        val q = checkNotNull(queue) { "Build MediaStoreMutations with the move queue (AND-05)" }
        val rows = if (sessionId == null) q.dao.queued() else q.dao.queuedInSession(sessionId)
        move(q, rows, target = PendingMove::toRelativePath, drop = q.dao::deleteQueued, fail = q.dao::markFailed) {
            q.dao.markApplied(it, System.currentTimeMillis())
        }
    }

    /**
     * Undo after apply (PRD §2.7): moves the `Applied` rows of [keys] back to `fromRelativePath`. A confirmed key
     * loses its row; any other row stays `Applied`, also on a decline.
     */
    override suspend fun reverseMoves(keys: Collection<String>): MutationResult = moveLock.withLock {
        val q = checkNotNull(queue) { "Build MediaStoreMutations with the move queue (AND-05)" }
        val rows = keys.distinct().mapNotNull { q.dao.get(it) }.filter { it.state == MoveState.Applied }
        move(q, rows, target = PendingMove::fromRelativePath, drop = null, fail = {}, done = q.dao::deleteApplied)
    }

    /** SP2: no dialog today, but it still goes through the consent launcher, and a cancel is a decline. */
    override suspend fun setFavorite(items: Collection<MediaItem>, favorite: Boolean) =
        mutate(items, send = { it.present }, request = { requests.favorite(it, favorite) }) {
            it?.present == true && it.favorite == favorite
        }

    override suspend fun requestWrite(items: Collection<MediaItem>) =
        mutate(items, send = { it.present }, request = requests::write) { it?.present == true }

    private class Row(val trashed: Boolean, val favorite: Boolean) {
        val present get() = !trashed
    }

    private suspend fun mutate(
        items: Collection<MediaItem>,
        send: (Row) -> Boolean,
        request: (List<Uri>) -> IntentSender,
        credit: (after: Row?) -> Boolean,
    ): MutationResult {
        val byKey = items.associateBy { it.key }
        val affected = mutableSetOf<String>()
        for (chunk in byKey.values.chunked(CHUNK)) {
            try {
                val before = rows(chunk.map { it.key })
                val sent = chunk.filter { item -> before[item.key]?.let(send) == true }
                if (sent.isEmpty()) continue
                if (!launch(request(sent.map { it.uri }))) return MutationResult(byKey.keys, affected, declined = true)
                // A re-query that cannot see a sent key's volume confirms nothing, so it must not read as "absent".
                check(volumes().containsAll(sent.map { it.volume })) { "A volume was detached during the request" }
                val after = rows(sent.map { it.key })
                sent.forEach { if (credit(after[it.key])) affected += it.key }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Consent request failed; ${affected.size} of ${byKey.size} credited", e)
                return MutationResult(byKey.keys, affected, declined = false, error = e)
            }
        }
        return MutationResult(byKey.keys, affected, declined = false)
    }

    /**
     * Moves each row's file to [target] (SP3): verify fingerprints, skip files already there, one write request per
     * chunk, then `RELATIVE_PATH` updates and a re-read. [done] runs only when the re-read shows the target folder.
     * [drop] (null = keep the row) runs for a key that was read with another fingerprint, or is gone under full
     * access from an attached volume (SAFE-14, SAFE-17).
     */
    private suspend fun move(
        q: MoveQueue,
        rows: List<PendingMove>,
        target: (PendingMove) -> String,
        drop: (suspend (String) -> Unit)?,
        fail: suspend (String) -> Unit,
        done: suspend (String) -> Unit,
    ): MutationResult {
        val byKey = rows.associateBy { it.assetKey }
        var requested = emptySet<String>()
        val affected = mutableSetOf<String>()
        try {
            val present = q.media.items(byKey.keys)
            val verified = q.keyGuard.verify(present.values)
            if (drop != null) {
                val attached = volumes()
                val full = access.state.value.media == MediaAccess.Full
                byKey.keys
                    .filter { key ->
                        if (key in present) key !in verified else full && key.substringBeforeLast(':') in attached
                    }
                    .forEach { drop(it) }
            }
            requested = byKey.keys.filterTo(LinkedHashSet()) { it in verified }
            fun there(item: MediaItem?, key: String) = item?.relativePath.equals(target(byKey.getValue(key)), ignoreCase = true)
            val (already, toMove) = requested.partition { there(present[it], it) }
            already.forEach { done(it); affected += it }
            for (chunk in toMove.chunked(CHUNK)) {
                if (!launch(requests.write(chunk.map { present.getValue(it).uri }))) {
                    return MutationResult(requested, affected, declined = true)
                }
                withContext(Dispatchers.IO) {
                    chunk.forEach { key ->
                        // One failed update must not stop the rest; the re-read below decides each row.
                        try {
                            q.relocate(present.getValue(key), target(byKey.getValue(key)))
                        } catch (e: Exception) {
                            Log.w(TAG, "Move of $key failed", e)
                        }
                    }
                }
                val after = q.media.items(chunk)
                chunk.forEach { key ->
                    if (there(after[key], key)) {
                        done(key)
                        affected += key
                    } else {
                        fail(key)
                    }
                }
            }
            return MutationResult(requested, affected, declined = false)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Move batch failed; ${affected.size} of ${byKey.size} moved", e)
            return MutationResult(requested, affected, declined = false, error = e)
        }
    }

    /**
     * The rows of [keys] with `MATCH_INCLUDE`, so a trashed row reads as trashed, not as gone. Absent keys are
     * missing. Throws when MediaStore gives no cursor: a failed read must never look like "everything is gone".
     */
    private suspend fun rows(keys: List<String>): Map<String, Row> = withContext(Dispatchers.IO) {
        keyChunks(keys, volumes()).flatMap { (volume, ids) ->
            context.contentResolver.queryFiles(
                volume,
                arrayOf(MediaColumns._ID, MediaColumns.IS_TRASHED, MediaColumns.IS_FAVORITE),
                "$MEDIA_SELECTION AND ${idIn(ids)}",
                MEDIA_ARGS + ids.map(Long::toString),
                MediaStore.MATCH_INCLUDE,
            ).let { checkNotNull(it) { "MediaStore returned no cursor" } }.use { c ->
                buildList { while (c.moveToNext()) add("$volume:${c.getLong(0)}" to Row(c.getInt(1) == 1, c.getInt(2) == 1)) }
            }
        }.toMap()
    }

    internal companion object {
        /** SP1: API 36 rejects more than 2,000 URIs per request; API 30 does not, but one size keeps one path. */
        const val CHUNK = 2000
        private const val TAG = "MediaStoreMutations"
    }
}
