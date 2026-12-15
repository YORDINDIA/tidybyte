package com.sakshammittal.tidybyte.core.media.write

import android.Manifest
import android.app.Application
import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import android.provider.MediaStore.MediaColumns
import androidx.exifinterface.media.ExifInterface
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sakshammittal.tidybyte.fakes.FakeMediaStore
import com.sakshammittal.tidybyte.fakes.mediaItem
import java.io.File
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MediaWriterTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val writer = MediaWriter(app)
    private lateinit var store: FakeMediaStore
    private val original = mediaItem(1, isFavorite = true, dateTakenMs = 1_600_000_000_000)

    @Before
    fun setUp() {
        store = FakeMediaStore.install()
        store.add(original)
        store.files[original.key] = jpeg(400, "original").also { file ->
            ExifInterface(file).apply {
                setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL, "2020:09:13 14:26:40")
                setAttribute(ExifInterface.TAG_OFFSET_TIME_ORIGINAL, "+02:00")
                setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_ROTATE_90.toString())
                setLatLong(48.8584, 2.2945)
                setAttribute(ExifInterface.TAG_XMP, XMP)
                saveAttributes()
            }
        }
        store.writable = true
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_MEDIA_LOCATION)
    }

    @Test
    fun savesACopyInTheSameFolderWithDateFavoriteGpsAndXmpDatesButNotTheOrientation() = runTest {
        val before = store.files.getValue(original.key).readBytes()
        val copy = jpeg(200, "copy")

        writer.copyMetadata(original, copy, "image/jpeg")
        val key = writer.save(original, copy, "image/jpeg")

        val row = row(key)
        assertEquals("DCIM/Camera/", row[MediaColumns.RELATIVE_PATH])
        assertEquals("IMG_1", row[MediaColumns.DISPLAY_NAME])
        assertEquals("image/jpeg", row[MediaColumns.MIME_TYPE])
        assertEquals("0", row[MediaColumns.IS_PENDING])
        assertEquals("1", row[MediaColumns.IS_FAVORITE])
        assertEquals("1600000000000", row[MediaColumns.DATE_TAKEN])
        assertEquals(copy.length().toString(), row[MediaColumns.SIZE])

        val saved = ExifInterface(store.files.getValue(key))
        assertEquals("2020:09:13 14:26:40", saved.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL))
        assertEquals("+02:00", saved.getAttribute(ExifInterface.TAG_OFFSET_TIME_ORIGINAL))
        // The encoder wrote upright pixels: a copied rotate-90 tag would turn the copy a second time.
        assertEquals(ExifInterface.ORIENTATION_UNDEFINED, saved.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_UNDEFINED))
        val latLong = checkNotNull(saved.latLong)
        assertEquals(48.8584, latLong[0], 1e-4)
        assertEquals(2.2945, latLong[1], 1e-4)
        val xmp = checkNotNull(saved.getAttribute(ExifInterface.TAG_XMP))
        assertTrue(xmp, "xmp:CreateDate=\"2020-09-13T14:26:40+02:00\"" in xmp)
        assertTrue(xmp, "photoshop:DateCreated=\"2020-09-13T14:26:40\"" in xmp)
        assertFalse("The Motion Photo flag must not carry over: $xmp", "MotionPhoto" in xmp)

        assertArrayEquals("The original's bytes stay as they were", before, store.files.getValue(original.key).readBytes())
        assertEquals(emptyList<String>(), store.deleted)
    }

    @Test
    fun aFailedWriteDeletesOnlyTheRowThatTheSameCallInserted() = runTest {
        for (point in listOf("open", "update")) {
            store.onWrite = { check(it != point) { "$point failed" } }
            val rowsBefore = keys()
            try {
                writer.save(original, jpeg(200, "copy"), "image/jpeg")
                fail("save must fail at $point")
            } catch (_: IllegalStateException) {
            }
            val inserted = store.deleted.last()
            assertFalse("$point: the deleted row is the new one", inserted in rowsBefore)
            assertEquals("$point: nothing else is deleted", rowsBefore, keys())
        }
        assertEquals(2, store.deleted.size)
        assertFalse(original.key in store.deleted)
        assertEquals(0, store.flag(original.key, MediaColumns.IS_TRASHED))

        store.onWrite = { check(it != "insert") { "insert failed" } }
        runCatching { writer.save(original, jpeg(200, "copy"), "image/jpeg") }
        assertEquals("No insert, nothing to delete", 2, store.deleted.size)

        // No caller can aim the delete: no method takes a URI, and save() deletes only its local `row`.
        val params = MediaWriter::class.java.declaredMethods.flatMap { it.parameterTypes.toList() }
        assertFalse(params.any { Uri::class.java.isAssignableFrom(it) })
    }

    @Test
    fun copyMetadataLeavesFormatsThatExifInterfaceCannotWrite() = runTest {
        val heic = File.createTempFile("copy", ".heic").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        writer.copyMetadata(original, heic, "image/heic")
        assertArrayEquals(byteArrayOf(1, 2, 3), heic.readBytes())
    }

    private fun jpeg(side: Int, name: String) = File.createTempFile(name, ".jpg").apply {
        outputStream().use { Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.GRAY) }.compress(Bitmap.CompressFormat.JPEG, 90, it) }
    }

    private fun keys(): Set<String> = query(null).map { "${it[MediaColumns.VOLUME_NAME]}:${it[MediaColumns._ID]}" }.toSet()

    private fun row(key: String) = query(key.substringAfter(':')).single()

    private fun query(id: String?): List<Map<String, String?>> = app.contentResolver.query(
        MediaStore.Files.getContentUri("external_primary"),
        null,
        Bundle().apply {
            putString(ContentResolver.QUERY_ARG_SQL_SELECTION, if (id == null) null else "${MediaColumns._ID} = ?")
            putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, listOfNotNull(id).toTypedArray())
            putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_INCLUDE)
        },
        null,
    )!!.use { c -> buildList { while (c.moveToNext()) add(c.columnNames.associateWith { c.getString(c.getColumnIndexOrThrow(it)) }) } }

    private companion object {
        const val XMP = "<x:xmpmeta xmlns:x=\"adobe:ns:meta/\"><rdf:RDF xmlns:rdf=\"http://www.w3.org/1999/02/22-rdf-syntax-ns#\">" +
            "<rdf:Description rdf:about=\"\" xmlns:xmp=\"http://ns.adobe.com/xap/1.0/\" xmlns:GCamera=\"http://ns.google.com/photos/1.0/camera/\" " +
            "xmp:CreateDate=\"2020-09-13T14:26:40+02:00\" GCamera:MotionPhoto=\"1\">" +
            "<photoshop:DateCreated xmlns:photoshop=\"http://ns.adobe.com/photoshop/1.0/\">2020-09-13T14:26:40</photoshop:DateCreated>" +
            "</rdf:Description></rdf:RDF></x:xmpmeta>"
    }
}
