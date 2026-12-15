package com.sakshammittal.tidybyte.core.media.store

import android.content.Context
import android.database.Cursor
import android.provider.MediaStore
import android.provider.MediaStore.MediaColumns
import com.sakshammittal.tidybyte.core.data.db.MoveDao
import com.sakshammittal.tidybyte.core.media.api.Album
import com.sakshammittal.tidybyte.core.media.api.LibraryChangeSource
import com.sakshammittal.tidybyte.core.media.api.MediaItem
import com.sakshammittal.tidybyte.core.media.api.MediaKind
import com.sakshammittal.tidybyte.core.media.api.MediaQueries
import com.sakshammittal.tidybyte.core.media.api.MediaQuery
import com.sakshammittal.tidybyte.core.media.api.MediaRepository
import com.sakshammittal.tidybyte.core.media.api.MediaRule
import com.sakshammittal.tidybyte.core.media.api.TrashedItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Reads images and videos from `MediaStore.Files`, one cursor per external volume (PRD §1.2). The SQL is only a
 * pre-filter; [MediaQuery.matches] and the sort comparator decide the result, so SQL and Kotlin cannot disagree.
 */
class MediaStoreRepository(
    private val context: Context,
    private val moves: MoveDao,
    changes: LibraryChangeSource,
    private val volumes: () -> Set<String> = { MediaStore.getExternalVolumeNames(context) },
) : MediaRepository, LibraryChangeSource by changes {

    // Folder membership changes only with the library epoch. Queued moves are
    // read on every call because they can change without a MediaStore event.
    private var cachedFolderEpoch = Int.MIN_VALUE
    private var cachedFolders: List<Album> = emptyList()

    override suspend fun query(query: MediaQuery): List<MediaItem> = withContext(Dispatchers.IO) {
        readLibrary(query, volumes(), requireComplete = false).orEmpty()
    }

    override suspend fun queryForReconciliation(query: MediaQuery, requiredKeys: Collection<String>): List<MediaItem>? =
        withContext(Dispatchers.IO) {
            val mounted = volumes().toSet()
            if (!mounted.containsAll(reconciliationChunks(requiredKeys).map { it.first })) return@withContext null
            readLibrary(query, mounted, requireComplete = true)?.takeIf { volumes() == mounted }
        }

    /** Accumulate and sort in one buffer. A 25,000-row cursor must not create several copies of the list. */
    private fun readLibrary(query: MediaQuery, mounted: Set<String>, requireComplete: Boolean): List<MediaItem>? {
        val (selection, args) = prefilter(query)
        val result = ArrayList<MediaItem>()
        val includeAll = query == MediaQueries.all
        for (volume in mounted) {
            val cursor = context.contentResolver.queryFiles(volume, ITEM_COLUMNS, selection, args)
            if (cursor == null) {
                if (requireComplete) return null
                continue
            }
            cursor.use {
                if (includeAll) result.ensureCapacity(result.size + it.count)
                while (it.moveToNext()) {
                    val row = it.item(volume)
                    if (includeAll || query.matches(row)) result.add(row)
                }
            }
        }
        result.sortWith(query.sort.comparator)
        return result
    }

    override suspend fun items(keys: Collection<String>): Map<String, MediaItem> = withContext(Dispatchers.IO) {
        readKeys(keys).flatMap { it.orEmpty() }.associateBy { it.key }
    }

    override suspend fun itemsForReconciliation(keys: Collection<String>): Map<String, MediaItem>? =
        withContext(Dispatchers.IO) {
            val chunks = reconciliationChunks(keys)
            val requestedVolumes = chunks.mapTo(mutableSetOf()) { it.first }
            // An absent volume is not evidence that its photos were deleted.
            if (!volumes().containsAll(requestedVolumes)) return@withContext null
            val result = mutableMapOf<String, MediaItem>()
            for ((volume, ids) in chunks) {
                val cursor = context.contentResolver.queryFiles(
                    volume, ITEM_COLUMNS, "$MEDIA_SELECTION AND ${idIn(ids)}", MEDIA_ARGS + ids.map(Long::toString),
                ) ?: return@withContext null
                cursor.use { rows -> rows.toItems(volume).forEach { result[it.key] = it } }
            }
            // The volume may have detached after the initial snapshot.
            result.takeIf { volumes().containsAll(requestedVolumes) }
        }

    /** One read per volume chunk of [keys]; a null entry is a chunk whose cursor was null. */
    private fun readKeys(keys: Collection<String>): List<List<MediaItem>?> =
        keyChunks(keys, volumes()).map { (volume, ids) ->
            context.contentResolver.queryFiles(
                volume, ITEM_COLUMNS, "$MEDIA_SELECTION AND ${idIn(ids)}", MEDIA_ARGS + ids.map(Long::toString),
            )?.use { it.toItems(volume) }
        }

    override suspend fun count(): Int = withContext(Dispatchers.IO) {
        volumes().sumOf { volume ->
            context.contentResolver.queryFiles(volume, arrayOf(MediaColumns._ID), MEDIA_SELECTION, MEDIA_ARGS)?.use { it.count }
                ?: error("MediaStore did not return a count for $volume")
        }
    }

    override suspend fun albums(): List<Album> {
        val currentEpoch = epoch.value
        val folders = if (cachedFolderEpoch == currentEpoch) {
            cachedFolders
        } else {
            // Do not cache an empty album list when a volume did not answer.
            val photos = queryForReconciliation(MediaQueries.all, emptyList())
                ?: error("MediaStore could not read all album folders")
            photos.groupBy { it.relativePath }
                .map { (path, items) -> Album(path, albumName(path), items.size, items.first().key) }
                .also {
                    cachedFolders = it
                    cachedFolderEpoch = currentEpoch
                }
        }
        val known = folders.map { it.relativePath.lowercase() }.toSet()
        val pending = moves.queued().map { it.toRelativePath }.distinctBy { it.lowercase() }
            .filter { it.lowercase() !in known }
            .map { Album(it, albumName(it), count = 0, coverKey = null, pendingOnly = true) }
        return (folders + pending).sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name })
    }

    private fun reconciliationChunks(keys: Collection<String>) =
        keyChunks(keys, keys.mapTo(mutableSetOf()) { it.substringBeforeLast(':') })

    private fun Cursor.toItems(volume: String): List<MediaItem> {
        val out = ArrayList<MediaItem>(count)
        while (moveToNext()) out += item(volume)
        return out
    }

    /** The row at the cursor. Indexes follow ITEM_COLUMNS. A NULL number reads as 0, so an unknown SIZE is 0 (SAFE-19). */
    private fun Cursor.item(volume: String): MediaItem = MediaItem(
        id = getLong(0),
        volume = volume,
        displayName = getString(1).orEmpty(),
        relativePath = getString(2).orEmpty(),
        bucketId = getLong(3),
        bucketName = getString(4).orEmpty(),
        mimeType = getString(5).orEmpty(),
        sizeBytes = getLong(6),
        dateTakenMs = if (isNull(7)) null else getLong(7),
        dateModifiedMs = getLong(8) * 1000,
        width = getInt(9),
        height = getInt(10),
        orientation = getInt(11),
        durationMs = getLong(12),
        isFavorite = getInt(13) == 1,
        generationModified = getLong(14),
    )

    override suspend fun trashed(): List<TrashedItem> = withContext(Dispatchers.IO) {
        val projection = ITEM_COLUMNS + MediaColumns.DATE_EXPIRES
        volumes().flatMap { volume ->
            context.contentResolver.queryFiles(volume, projection, MEDIA_SELECTION, MEDIA_ARGS, MediaStore.MATCH_ONLY)?.use { cursor ->
                buildList<TrashedItem> {
                    while (cursor.moveToNext()) {
                        add(TrashedItem(cursor.item(volume), if (cursor.isNull(EXPIRES_INDEX)) null else cursor.getLong(EXPIRES_INDEX)))
                    }
                }
            } ?: error("MediaStore did not return the trash for $volume")
        }.sortedBy { it.expiresAtSec ?: Long.MAX_VALUE }
    }

    internal companion object {
        val ITEM_COLUMNS = arrayOf(
            MediaColumns._ID,
            MediaColumns.DISPLAY_NAME,
            MediaColumns.RELATIVE_PATH,
            MediaColumns.BUCKET_ID,
            MediaColumns.BUCKET_DISPLAY_NAME,
            MediaColumns.MIME_TYPE,
            MediaColumns.SIZE,
            MediaColumns.DATE_TAKEN,
            MediaColumns.DATE_MODIFIED,
            MediaColumns.WIDTH,
            MediaColumns.HEIGHT,
            MediaColumns.ORIENTATION,
            MediaColumns.DURATION,
            MediaColumns.IS_FAVORITE,
            MediaColumns.GENERATION_MODIFIED,
        )

        private const val ESCAPE = "\\"

        /** The `DATE_EXPIRES` column, after ITEM_COLUMNS. */
        private const val EXPIRES_INDEX = 15

        fun albumName(relativePath: String) = relativePath.trimEnd('/').substringAfterLast('/')

        /**
         * A SQL superset of [MediaQuery.matches]: each clause drops only rows the predicate drops too. `exclude` and
         * `excludeFavorites` stay in Kotlin, because their SQL form could drop a row with a NULL column that the
         * predicate keeps. `MediaKind.Image` goes through a case-sensitive GLOB that keeps a NULL type, like the
         * predicate's `startsWith`. The screen-recording rule stays in Kotlin: its `uppercase()` can turn one
         * character into two (`ﬁ` into `FI`), which no LIKE pattern follows.
         */
        fun prefilter(q: MediaQuery): Pair<String, List<String>> {
            val where = mutableListOf(MEDIA_SELECTION)
            val args = MEDIA_ARGS.toMutableList()
            fun anyLike(vararg likes: Pair<String, String>) {
                where += likes.joinToString(" OR ", "(", ")") { "${it.first} LIKE ? ESCAPE ?" }
                likes.forEach { args += listOf(it.second, ESCAPE) }
            }
            if (q.kind == MediaKind.Video) anyLike(MediaColumns.MIME_TYPE to "video/%")
            if (q.kind == MediaKind.Image) {
                where += "(${MediaColumns.MIME_TYPE} IS NULL OR ${MediaColumns.MIME_TYPE} NOT GLOB ?)"
                args += "video/*"
            }
            q.takenAtOrBeforeMs?.let {
                // A NULL DATE_TAKEN falls back to DATE_MODIFIED in the predicate.
                where += "(${MediaColumns.DATE_TAKEN} IS NULL OR ${MediaColumns.DATE_TAKEN} <= ?)"
                args += it.toString()
            }
            q.minSizeBytes?.takeIf { it > 0 }?.let {
                where += "${MediaColumns.SIZE} >= ?"
                args += it.toString()
            }
            // An empty folder or prefix also matches a NULL RELATIVE_PATH, which LIKE never does.
            if (q.folders.isNotEmpty() && q.folders.none { it.isEmpty() }) {
                anyLike(*q.folders.map { MediaColumns.RELATIVE_PATH to likeLiteral(it) }.toTypedArray())
            }
            if (q.pathPrefixes.isNotEmpty() && q.pathPrefixes.none { it.isEmpty() }) {
                anyLike(*q.pathPrefixes.map { MediaColumns.RELATIVE_PATH to likeLiteral(it) + "%" }.toTypedArray())
            }
            if (q.require == MediaRule.Screenshot) {
                anyLike(
                    MediaColumns.RELATIVE_PATH to "%" + likeLiteral("Screenshots/") + "%",
                    MediaColumns.DISPLAY_NAME to likeLiteral("Screenshot_") + "%",
                )
            }
            return where.joinToString(" AND ") to args
        }
    }
}
