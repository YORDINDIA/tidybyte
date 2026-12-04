package com.sakshammittal.tidybyte.core.media.mutation

import android.content.ContentResolver
import android.content.Context
import android.content.IntentSender
import android.net.Uri
import android.provider.MediaStore
import android.provider.MediaStore.MediaColumns
import android.util.Log
import com.sakshammittal.tidybyte.core.media.api.AccessRepository
import com.sakshammittal.tidybyte.core.media.api.MediaAccess
import com.sakshammittal.tidybyte.core.media.api.MediaItem
import com.sakshammittal.tidybyte.core.media.api.MediaMutations
import com.sakshammittal.tidybyte.core.media.api.MutationResult
import com.sakshammittal.tidybyte.core.media.store.MEDIA_ARGS
import com.sakshammittal.tidybyte.core.media.store.MEDIA_SELECTION
import com.sakshammittal.tidybyte.core.media.store.idIn
import com.sakshammittal.tidybyte.core.media.store.keyChunks
import com.sakshammittal.tidybyte.core.media.store.queryFiles
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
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
) : MediaMutations {

    /** [launch] is `ConsentLauncher::launch`: true only on `RESULT_OK`. */
    constructor(context: Context, access: AccessRepository, launch: suspend (IntentSender) -> Boolean) : this(
        context,
        access,
        launch,
        { MediaStore.getExternalVolumeNames(context) },
        SystemRequests(context.contentResolver),
    )

    /** Credits a key that was present and is now trashed, or now absent under full access only (SAFE-07, SAFE-17). */
    override suspend fun trash(items: Collection<MediaItem>) =
        mutate(items, send = { it.present }, request = { requests.trash(it, true) }) { after ->
            after?.trashed == true || (after == null && access.state.value.media == MediaAccess.Full)
        }

    /** Sends only the keys that are trashed now; credits those present and not trashed after (SAFE-20). */
    override suspend fun restore(items: Collection<MediaItem>) =
        mutate(items, send = { it.trashed }, request = { requests.trash(it, false) }) { it?.present == true }

    // shortcut: moves are AND-05 (Wave 2), replace this error() with the queue apply then.
    override suspend fun applyPendingMoves(sessionId: String?): MutationResult = error("Wave 2: AND-05")

    // shortcut: undo after apply is AND-05 (Wave 2) too.
    override suspend fun reverseMoves(keys: Collection<String>): MutationResult = error("Wave 2: AND-05")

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
