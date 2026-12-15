package com.sakshammittal.tidybyte.core.media.store

import android.content.ContentResolver
import android.database.Cursor
import android.os.Bundle
import android.provider.MediaStore
import android.provider.MediaStore.Files.FileColumns
import android.provider.MediaStore.MediaColumns
import com.sakshammittal.tidybyte.core.data.db.MAX_SQL_ARGS

/** Every read: images and videos only. Trashed and pending rows are left out through the query args. */
internal const val MEDIA_SELECTION = "${FileColumns.MEDIA_TYPE} IN (?, ?)"
internal val MEDIA_ARGS = listOf(FileColumns.MEDIA_TYPE_IMAGE.toString(), FileColumns.MEDIA_TYPE_VIDEO.toString())

/** One `MediaStore.Files` cursor on [volume]. Selection values are bound, never inlined. */
internal fun ContentResolver.queryFiles(
    volume: String,
    projection: Array<String>,
    selection: String,
    args: List<String>,
    matchTrashed: Int = MediaStore.MATCH_EXCLUDE,
): Cursor? = query(
    MediaStore.Files.getContentUri(volume),
    projection,
    Bundle().apply {
        putString(ContentResolver.QUERY_ARG_SQL_SELECTION, selection)
        putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, args.toTypedArray())
        putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, matchTrashed)
        putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_EXCLUDE)
    },
    null,
)

/** [keys] as (volume, `_ID` chunk) pairs. A malformed key, or a key on a volume not in [volumes], is skipped: absent. */
internal fun keyChunks(keys: Collection<String>, volumes: Set<String>): List<Pair<String, List<Long>>> =
    keys.mapNotNull { key -> key.substringAfterLast(':').toLongOrNull()?.let { key.substringBeforeLast(':') to it } }
        .filter { it.first in volumes }
        .groupBy({ it.first }, { it.second })
        .flatMap { (volume, ids) -> ids.distinct().chunked(MAX_SQL_ARGS).map { volume to it } }

internal fun idIn(ids: List<Long>) = "${MediaColumns._ID} IN (${ids.joinToString(",") { "?" }})"

/**
 * [s] as a LIKE pattern that matches at least every string `equals(s, ignoreCase = true)` accepts. `\`, `%` and
 * `_` are escaped (use `ESCAPE '\'`). A non-ASCII code point, and i, k and s (whose case partners include
 * non-ASCII letters, such as the Kelvin sign), become `_`, because SQLite folds case for ASCII only.
 */
internal fun likeLiteral(s: String): String = buildString {
    s.codePoints().forEach { cp ->
        when {
            cp == '\\'.code || cp == '%'.code || cp == '_'.code -> append('\\').appendCodePoint(cp)
            cp > 0x7F || cp.toChar() in "iIkKsS" -> append('_')
            else -> appendCodePoint(cp)
        }
    }
}
