package com.sakshammittal.tidybyte.core.media.write

import android.Manifest
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.provider.MediaStore
import android.provider.MediaStore.MediaColumns
import androidx.exifinterface.media.ExifInterface
import com.sakshammittal.tidybyte.core.media.api.MediaItem
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/**
 * Saves a compressed copy next to its original (AND-33). The only class that inserts media rows. It deletes
 * nothing but the one pending row that the same [save] call inserted, when that call fails (SAFE-04).
 */
class MediaWriter(private val context: Context) {
    private val resolver get() = context.contentResolver

    /** A published copy must still open and contain the number of bytes MediaStore indexed. */
    internal suspend fun isReadableCopy(item: MediaItem): Boolean = withContext(Dispatchers.IO) {
        if (item.sizeBytes <= 0) return@withContext false
        try {
            val descriptor = resolver.openFileDescriptor(item.uri, "r") ?: return@withContext false
            android.os.ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { stream ->
                // A regular file with both endpoints readable. Do not decode every copy again on a consent path.
                if (descriptor.statSize != item.sizeBytes || stream.read() == -1) {
                    false
                } else {
                    stream.channel.position(item.sizeBytes - 1)
                    stream.read() != -1
                }
            }
        } catch (e: Exception) {
            if (e is kotlin.coroutines.cancellation.CancellationException) throw e
            false
        }
    }

    /**
     * Copies the EXIF dates and GPS, and the XMP dates, of [original] into [file]. Run it before the size check: the
     * tags add bytes. Not the orientation: a re-encoded photo has upright pixels, and a byte copy keeps its own tag.
     * Does nothing when [mimeType] is not JPEG, PNG or WebP (ExifInterface writes only those).
     */
    suspend fun copyMetadata(original: MediaItem, file: File, mimeType: String) = withContext(Dispatchers.IO) {
        if (mimeType !in WRITABLE || !ExifInterface.isSupportedMimeType(original.mimeType)) return@withContext
        // Without ACCESS_MEDIA_LOCATION MediaStore redacts the GPS tags, so the copy has none.
        val located = context.checkSelfPermission(Manifest.permission.ACCESS_MEDIA_LOCATION) == PackageManager.PERMISSION_GRANTED
        val source = checkNotNull(resolver.openFileDescriptor(if (located) MediaStore.setRequireOriginal(original.uri) else original.uri, "r")) {
            "Cannot open ${original.key}"
        }.use { pfd -> FileInputStream(pfd.fileDescriptor).use { ExifInterface(it) } }
        val target = ExifInterface(file)
        for (tag in TAGS) source.getAttribute(tag)?.let { target.setAttribute(tag, it) }
        xmpDates(source.getAttribute(ExifInterface.TAG_XMP))?.let { target.setAttribute(ExifInterface.TAG_XMP, it) }
        target.saveAttributes()
    }

    /**
     * Inserts [file] as a new item with `IS_PENDING=1` in the folder of [original], streams the bytes, then
     * publishes it with the original's `DATE_TAKEN` and `IS_FAVORITE`. Returns the key of the copy. When any
     * step fails it deletes its own pending row and rethrows.
     */
    suspend fun save(original: MediaItem, file: File, mimeType: String): String = withContext(Dispatchers.IO) {
        val collection = if (mimeType.startsWith("video/")) {
            MediaStore.Video.Media.getContentUri(original.volume)
        } else {
            MediaStore.Images.Media.getContentUri(original.volume)
        }
        val row = checkNotNull(
            resolver.insert(
                collection,
                ContentValues().apply {
                    // No extension: MediaStore adds the one for MIME_TYPE, and a numbered suffix when the name is taken.
                    put(MediaColumns.DISPLAY_NAME, original.displayName.substringBeforeLast('.'))
                    put(MediaColumns.MIME_TYPE, mimeType)
                    put(MediaColumns.RELATIVE_PATH, original.relativePath)
                    put(MediaColumns.IS_PENDING, 1)
                },
            ),
        ) { "MediaStore refused the copy of ${original.key}" }
        try {
            checkNotNull(resolver.openFileDescriptor(row, "w")) { "Cannot open $row" }.use { pfd ->
                FileOutputStream(pfd.fileDescriptor).use { out -> file.inputStream().use { it.copyTo(out) } }
            }
            val publish = ContentValues().apply {
                put(MediaColumns.IS_PENDING, 0)
                original.dateTakenMs?.let { put(MediaColumns.DATE_TAKEN, it) }
                put(MediaColumns.IS_FAVORITE, if (original.isFavorite) 1 else 0)
            }
            check(resolver.update(row, publish, null, null) == 1) { "MediaStore did not publish $row" }
            "${original.volume}:${ContentUris.parseId(row)}"
        } catch (e: Throwable) {
            // Only `row`: the item this call inserted. A failed cleanup leaves a pending row that MediaStore expires.
            withContext(NonCancellable) { runCatching { resolver.delete(row, null, null) } }
            throw e
        }
    }

    private companion object {
        val WRITABLE = setOf("image/jpeg", "image/png", "image/webp")

        val TAGS = listOf(
            ExifInterface.TAG_DATETIME,
            ExifInterface.TAG_DATETIME_ORIGINAL,
            ExifInterface.TAG_DATETIME_DIGITIZED,
            ExifInterface.TAG_OFFSET_TIME,
            ExifInterface.TAG_OFFSET_TIME_ORIGINAL,
            ExifInterface.TAG_OFFSET_TIME_DIGITIZED,
            ExifInterface.TAG_SUBSEC_TIME,
            ExifInterface.TAG_SUBSEC_TIME_ORIGINAL,
            ExifInterface.TAG_SUBSEC_TIME_DIGITIZED,
            ExifInterface.TAG_GPS_VERSION_ID,
            ExifInterface.TAG_GPS_LATITUDE,
            ExifInterface.TAG_GPS_LATITUDE_REF,
            ExifInterface.TAG_GPS_LONGITUDE,
            ExifInterface.TAG_GPS_LONGITUDE_REF,
            ExifInterface.TAG_GPS_ALTITUDE,
            ExifInterface.TAG_GPS_ALTITUDE_REF,
            ExifInterface.TAG_GPS_TIMESTAMP,
            ExifInterface.TAG_GPS_DATESTAMP,
            ExifInterface.TAG_GPS_IMG_DIRECTION,
            ExifInterface.TAG_GPS_IMG_DIRECTION_REF,
            ExifInterface.TAG_GPS_SPEED,
            ExifInterface.TAG_GPS_SPEED_REF,
            ExifInterface.TAG_GPS_PROCESSING_METHOD,
        )

        private val XMP_DATES = listOf("xmp:CreateDate", "xmp:ModifyDate", "photoshop:DateCreated", "exif:DateTimeOriginal")

        /**
         * A new XMP packet with only the date properties of [xmp]. Copying the whole packet would also copy
         * properties that no longer hold, such as the Motion Photo offsets of a video the copy does not have.
         */
        fun xmpDates(xmp: String?): String? {
            if (xmp == null) return null
            val dates = XMP_DATES.mapNotNull { name ->
                Regex("""$name\s*=\s*"([^"<&]*)"|<$name(?:\s[^>]*)?>([^<&]*)</$name>""").find(xmp)
                    ?.let { m -> "$name=\"${m.groupValues[1].ifEmpty { m.groupValues[2] }.trim()}\"" }
            }
            if (dates.isEmpty()) return null
            return "<x:xmpmeta xmlns:x=\"adobe:ns:meta/\"><rdf:RDF xmlns:rdf=\"http://www.w3.org/1999/02/22-rdf-syntax-ns#\">" +
                "<rdf:Description rdf:about=\"\" xmlns:xmp=\"http://ns.adobe.com/xap/1.0/\" " +
                "xmlns:photoshop=\"http://ns.adobe.com/photoshop/1.0/\" xmlns:exif=\"http://ns.adobe.com/exif/1.0/\" " +
                "${dates.joinToString(" ")}/></rdf:RDF></x:xmpmeta>"
        }
    }
}
