package com.sakshammittal.tidybyte.fakes

import android.content.ContentProvider
import android.content.ContentResolver
import android.content.ContentValues
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import android.content.ContentUris
import android.os.Bundle
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.provider.MediaStore.Files.FileColumns
import android.provider.MediaStore.MediaColumns
import com.sakshammittal.tidybyte.core.media.api.MediaItem
import java.io.File
import java.io.FileNotFoundException
import org.robolectric.Robolectric

/**
 * The `media` provider on the JVM: a real in-memory SQLite `files` table, so production selections run as SQL.
 * Honours the volume in the URI, `QUERY_ARG_MATCH_TRASHED` and `QUERY_ARG_MATCH_PENDING`, and records each query.
 * Any write through the resolver fails the test (SAFE-04: the app never deletes or updates rows itself), unless
 * [writable] is true: then it inserts, updates and deletes rows as MediaStore does for the app's own items, logs
 * each delete in [deleted], and serves bytes through `openFile` from [files].
 */
class FakeMediaStore : ContentProvider() {
    data class Query(val volume: String, val selection: String?, val args: List<String>, val matchTrashed: Int)

    val queries = mutableListOf<Query>()

    /** True: every query answers null, as a provider that failed does. */
    var nullCursor = false

    /** True: insert, update and delete work, as for the app's own rows (AND-33 MediaWriter tests only). */
    var writable = false

    /** The keys of every deleted row, in order. */
    val deleted = mutableListOf<String>()

    /** The bytes of each row, by key. Inserted rows get an empty file. A key with no file cannot be opened. */
    val files = mutableMapOf<String, File>()

    /**
     * Runs at each point of a write: "insert" (before the row exists), "inserted" (after), "open" (a write open) and
     * "update". Throw from it to fail the write there, or throw an `Error` to stand for a process death.
     */
    var onWrite: (String) -> Unit = {}
    private var nextId = 1_000L
    private val db: SQLiteDatabase = SQLiteDatabase.create(null).apply {
        execSQL(
            "CREATE TABLE files (${MediaColumns._ID} INTEGER, ${MediaColumns.VOLUME_NAME} TEXT, " +
                "${MediaColumns.DISPLAY_NAME} TEXT, ${MediaColumns.RELATIVE_PATH} TEXT, ${MediaColumns.BUCKET_ID} INTEGER, " +
                "${MediaColumns.BUCKET_DISPLAY_NAME} TEXT, ${MediaColumns.MIME_TYPE} TEXT, ${FileColumns.MEDIA_TYPE} INTEGER, " +
                "${MediaColumns.SIZE} INTEGER, ${MediaColumns.DATE_TAKEN} INTEGER, ${MediaColumns.DATE_MODIFIED} INTEGER, " +
                "${MediaColumns.WIDTH} INTEGER, ${MediaColumns.HEIGHT} INTEGER, ${MediaColumns.ORIENTATION} INTEGER, " +
                "${MediaColumns.DURATION} INTEGER, ${MediaColumns.IS_FAVORITE} INTEGER, " +
                "${MediaColumns.GENERATION_MODIFIED} INTEGER, ${MediaColumns.IS_PENDING} INTEGER DEFAULT 0, " +
                "${MediaColumns.IS_TRASHED} INTEGER DEFAULT 0, ${MediaColumns.DATE_EXPIRES} INTEGER, " +
                "PRIMARY KEY (${MediaColumns.VOLUME_NAME}, ${MediaColumns._ID}))",
        )
    }

    fun add(vararg items: MediaItem) = items.forEach { insert(values(it)) }

    /** Inserts one raw row; use [values] and `putNull` for NULL columns. */
    fun insert(values: ContentValues) {
        db.insertOrThrow("files", null, values)
    }

    fun values(item: MediaItem, trashed: Boolean = false, pending: Boolean = false) = ContentValues().apply {
        put(MediaColumns._ID, item.id)
        put(MediaColumns.VOLUME_NAME, item.volume)
        put(MediaColumns.DISPLAY_NAME, item.displayName)
        put(MediaColumns.RELATIVE_PATH, item.relativePath)
        put(MediaColumns.BUCKET_ID, item.bucketId)
        put(MediaColumns.BUCKET_DISPLAY_NAME, item.bucketName)
        put(MediaColumns.MIME_TYPE, item.mimeType)
        put(FileColumns.MEDIA_TYPE, if (item.isVideo) FileColumns.MEDIA_TYPE_VIDEO else FileColumns.MEDIA_TYPE_IMAGE)
        put(MediaColumns.SIZE, item.sizeBytes)
        put(MediaColumns.DATE_TAKEN, item.dateTakenMs)
        put(MediaColumns.DATE_MODIFIED, item.dateModifiedMs / 1000)
        put(MediaColumns.WIDTH, item.width)
        put(MediaColumns.HEIGHT, item.height)
        put(MediaColumns.ORIENTATION, item.orientation)
        put(MediaColumns.DURATION, item.durationMs)
        put(MediaColumns.IS_FAVORITE, if (item.isFavorite) 1 else 0)
        put(MediaColumns.GENERATION_MODIFIED, item.generationModified)
        put(MediaColumns.IS_PENDING, if (pending) 1 else 0)
        put(MediaColumns.IS_TRASHED, if (trashed) 1 else 0)
    }

    /** What the system does after a consent: sets [column] on the rows of [keys]. */
    fun set(keys: Collection<String>, column: String, value: Int) = keys.forEach { key ->
        db.execSQL(
            "UPDATE files SET $column = ? WHERE ${MediaColumns.VOLUME_NAME} = ? AND ${MediaColumns._ID} = ?",
            arrayOf<Any>(value, key.substringBefore(':'), key.substringAfter(':')),
        )
    }

    /** Drops rows from the table, as if another app or the system removed them. */
    fun vanish(keys: Collection<String>) = keys.forEach { key ->
        db.execSQL(
            "DELETE FROM files WHERE ${MediaColumns.VOLUME_NAME} = ? AND ${MediaColumns._ID} = ?",
            arrayOf(key.substringBefore(':'), key.substringAfter(':')),
        )
    }

    fun flag(key: String, column: String): Int? = db.rawQuery(
        "SELECT $column FROM files WHERE ${MediaColumns.VOLUME_NAME} = ? AND ${MediaColumns._ID} = ?",
        arrayOf(key.substringBefore(':'), key.substringAfter(':')),
    ).use { if (it.moveToFirst()) it.getInt(0) else null }

    override fun query(uri: Uri, projection: Array<String>?, queryArgs: Bundle?, cancellationSignal: CancellationSignal?): Cursor? {
        if (nullCursor) return null
        val volume = uri.pathSegments[0]
        val selection = queryArgs?.getString(ContentResolver.QUERY_ARG_SQL_SELECTION)
        val args = queryArgs?.getStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS).orEmpty().toList()
        val trashed = queryArgs?.getInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_EXCLUDE) ?: MediaStore.MATCH_EXCLUDE
        val pending = queryArgs?.getInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_EXCLUDE) ?: MediaStore.MATCH_EXCLUDE
        queries += Query(volume, selection, args, trashed)
        val where = listOfNotNull(
            "${MediaColumns.VOLUME_NAME} = ?",
            match(MediaColumns.IS_TRASHED, trashed),
            match(MediaColumns.IS_PENDING, pending),
            selection?.let { "($it)" },
        ).joinToString(" AND ")
        return db.query("files", projection, where, (listOf(volume) + args).toTypedArray(), null, null, null)
    }

    private fun match(column: String, mode: Int) = when (mode) {
        MediaStore.MATCH_INCLUDE -> null
        MediaStore.MATCH_ONLY -> "$column = 1"
        else -> "$column = 0"
    }

    override fun query(uri: Uri, projection: Array<String>?, selection: String?, selectionArgs: Array<String>?, sortOrder: String?) =
        error("Use the Bundle query")

    override fun onCreate() = true
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? {
        check(writable) { "The app never inserts media rows here" }
        onWrite("insert")
        val volume = uri.pathSegments[0]
        val id = nextId++
        val path = values?.getAsString(MediaColumns.RELATIVE_PATH).orEmpty()
        insert(
            ContentValues(values).apply {
                put(MediaColumns._ID, id)
                put(MediaColumns.VOLUME_NAME, volume)
                put(FileColumns.MEDIA_TYPE, if ("video" in uri.pathSegments) FileColumns.MEDIA_TYPE_VIDEO else FileColumns.MEDIA_TYPE_IMAGE)
                put(MediaColumns.BUCKET_ID, path.hashCode())
                put(MediaColumns.BUCKET_DISPLAY_NAME, path.trimEnd('/').substringAfterLast('/'))
                put(MediaColumns.SIZE, 0)
                put(MediaColumns.DATE_MODIFIED, 1)
                put(MediaColumns.WIDTH, 0)
                put(MediaColumns.HEIGHT, 0)
                put(MediaColumns.ORIENTATION, 0)
                put(MediaColumns.DURATION, 0)
                put(MediaColumns.GENERATION_MODIFIED, 1)
                if (!containsKey(MediaColumns.IS_FAVORITE)) put(MediaColumns.IS_FAVORITE, 0)
            },
        )
        files["$volume:$id"] = File.createTempFile("fake-media", null).apply { deleteOnExit() }
        onWrite("inserted")
        return ContentUris.withAppendedId(uri, id)
    }

    /** Sets [values] on the row of [uri]; `SIZE` follows the row's file, as the scan on publish does. */
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<String>?): Int {
        check(writable) { "Updates need a consent request first" }
        onWrite("update")
        val key = key(uri)
        val row = ContentValues(values).apply { files[key]?.let { put(MediaColumns.SIZE, it.length()) } }
        return db.update("files", row, "${MediaColumns.VOLUME_NAME} = ? AND ${MediaColumns._ID} = ?", key.split(':').toTypedArray())
    }

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<String>?): Int {
        check(writable) { "SAFE-04: the app never deletes media rows" }
        val key = key(uri)
        deleted += key
        return db.delete("files", "${MediaColumns.VOLUME_NAME} = ? AND ${MediaColumns._ID} = ?", key.split(':').toTypedArray())
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (mode != "r") onWrite("open")
        val file = files[key(uri)] ?: throw FileNotFoundException("No bytes for $uri")
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.parseMode(mode))
    }

    private fun key(uri: Uri) = "${uri.pathSegments[0]}:${ContentUris.parseId(uri)}"

    companion object {
        /** Registers a fresh fake as the `media` authority. Call from a Robolectric test. */
        fun install(): FakeMediaStore = Robolectric.setupContentProvider(FakeMediaStore::class.java, MediaStore.AUTHORITY)
    }
}
