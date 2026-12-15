package com.sakshammittal.tidybyte.feature.cleanup

import android.content.ContentValues
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.provider.MediaStore
import android.provider.MediaStore.MediaColumns
import androidx.exifinterface.media.ExifInterface
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sakshammittal.tidybyte.core.analysis.motion.FileChannelSource
import com.sakshammittal.tidybyte.core.analysis.motion.MotionPhotoParser
import com.sakshammittal.tidybyte.core.analysis.motion.MotionPhotoStrip
import com.sakshammittal.tidybyte.core.analysis.motion.withMotionBytes
import com.sakshammittal.tidybyte.core.data.db.CompressionOutcome
import com.sakshammittal.tidybyte.core.data.db.TidyDatabase
import com.sakshammittal.tidybyte.core.data.guard.FingerprintAssetKeyGuard
import com.sakshammittal.tidybyte.core.data.journal.CompressionJournal
import com.sakshammittal.tidybyte.core.media.NoLibraryChanges
import com.sakshammittal.tidybyte.core.media.access.AndroidAccessRepository
import com.sakshammittal.tidybyte.core.media.api.MediaItem
import com.sakshammittal.tidybyte.core.media.api.MediaQueries
import com.sakshammittal.tidybyte.core.media.api.MediaQuery
import com.sakshammittal.tidybyte.core.media.api.MediaSort
import com.sakshammittal.tidybyte.core.media.mutation.MediaStoreMutations
import com.sakshammittal.tidybyte.core.media.store.MediaStoreRepository
import com.sakshammittal.tidybyte.core.media.write.MediaWriter
import com.sakshammittal.tidybyte.core.work.compression.CompressionProgress
import com.sakshammittal.tidybyte.core.work.compression.CompressionRunner
import com.sakshammittal.tidybyte.feature.cleanup.common.deviceEncoderTypes
import com.sakshammittal.tidybyte.feature.cleanup.photocompression.PhotoBatchEncoder
import com.sakshammittal.tidybyte.feature.cleanup.photocompression.PhotoCodec
import com.sakshammittal.tidybyte.feature.cleanup.photocompression.PhotoCompressionPolicy
import com.sakshammittal.tidybyte.feature.cleanup.photocompression.PhotoFormat
import com.sakshammittal.tidybyte.feature.cleanup.photocompression.PhotoPreset
import com.sakshammittal.tidybyte.spike.Spike
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import kotlin.random.Random
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * AND-36 on a device (D6, SP9): the real `PhotoCodec` at Balanced on 3 large JPEGs that the test inserts itself in
 * [FOLDER]. One has EXIF orientation 6. Copy-only, so no trash dialog: the swap is `CompressionDeviceTest`'s. Logs the
 * format the device chose and each size as `SPIKE AND36 ...`. Removes its own photos and copies at the end.
 */
@RunWith(AndroidJUnit4::class)
class PhotoCompressionDeviceTest {
    private val db = Room.databaseBuilder(Spike.ctx, TidyDatabase::class.java, DB_NAME).build()
    private val media = MediaStoreRepository(Spike.ctx, db.moves(), NoLibraryChanges)
    private val access = AndroidAccessRepository(Spike.ctx)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @After
    fun tearDown() {
        scope.cancel()
        db.close()
        Spike.ctx.deleteDatabase(DB_NAME)
    }

    /** A noisy 4000 x 3000 JPEG at quality 95 (well over 2 MB) with [date] and [orientation] in its EXIF. */
    private fun insert(name: String, date: String, orientation: Int) {
        val file = File(Spike.ctx.cacheDir, name)
        val random = Random(name.hashCode())
        val bitmap = Bitmap.createBitmap(4000, 3000, Bitmap.Config.ARGB_8888)
        val row = IntArray(4000)
        for (y in 0 until 3000) {
            for (x in row.indices) row[x] = 0xFF000000.toInt() or random.nextInt(0x1000000)
            bitmap.setPixels(row, 0, 4000, 0, y, 4000, 1)
        }
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 95, it) }
        bitmap.recycle()
        ExifInterface(file).apply {
            setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL, date)
            setAttribute(ExifInterface.TAG_ORIENTATION, orientation.toString())
        }.saveAttributes()
        val values = ContentValues().apply {
            put(MediaColumns.DISPLAY_NAME, name)
            put(MediaColumns.MIME_TYPE, "image/jpeg")
            put(MediaColumns.RELATIVE_PATH, FOLDER)
            put(MediaColumns.IS_PENDING, 1)
        }
        val uri = checkNotNull(Spike.cr.insert(MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values))
        checkNotNull(Spike.cr.openOutputStream(uri)).use { out -> file.inputStream().use { it.copyTo(out) } }
        Spike.cr.update(uri, ContentValues().apply { put(MediaColumns.IS_PENDING, 0) }, null, null)
        file.delete()
    }

    /** The test's own rows: it inserted the originals and the app inserted the copies, so no consent is needed. */
    private fun removeOwn(items: Collection<MediaItem>) = items.forEach { Spike.cr.delete(it.uri, null, null) }

    private suspend fun seedPhoto(): MediaItem {
        Spike.grantMediaRead()
        val photos = media.query(MediaQueries.album("Pictures/TBSeed/Bulk/"))
        assumeTrue("seed.py bulk set missing", photos.isNotEmpty())
        return photos.first()
    }

    /** D6. Use the actual decoder and JPEG writer with a device capability list that has no HEIF encoder. */
    @Test
    fun noHeifEncoderProducesADecodableJpeg(): Unit = runBlocking {
        val item = seedPhoto()
        val format = PhotoFormat.choose(setOf("video/avc", "image/jpeg"))
        val out = File.createTempFile("fallback", ".jpg", Spike.ctx.cacheDir)
        try {
            val mime = PhotoCodec(Spike.ctx, format).compress(item, PhotoPreset.Balanced, out)
            assertEquals("image/jpeg", mime)
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(out.path, bounds)
            assertEquals(mime, bounds.outMimeType)
            assertTrue(bounds.outWidth > 0 && bounds.outHeight > 0)
        } finally {
            out.delete()
        }
    }

    /** HEIC with an embedded MP4 must never be compressed into a still image, even with a generic filename. */
    @Test
    fun heicWithMotionVideoIsRejectedBeforeDecoding(): Unit = runBlocking {
        val photo = seedPhoto()
        val original = photo.copy(displayName = "renamed.heic", mimeType = "image/heic")
        val input = File.createTempFile("motion", ".heic", Spike.ctx.cacheDir)
        val out = File.createTempFile("still", ".jpg", Spike.ctx.cacheDir)
        try {
            // A normal HEIC starts with its own ftyp. Only the second ftyp, inside mpvd, is a movie.
            if (PhotoFormat.choose(deviceEncoderTypes()) == PhotoFormat.Heic) {
                val mime = PhotoCodec(Spike.ctx, PhotoFormat.Heic).compress(photo, PhotoPreset.Balanced, input)
                assertEquals("image/heic", mime)
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(input.path, bounds)
                assertTrue("HEIC still is readable", bounds.outWidth > 0 && bounds.outHeight > 0)
            } else {
                // Preserve the byte check on a device without an encoder.
                DataOutputStream(input.outputStream()).use { file ->
                    file.writeInt(20)
                    file.writeBytes("ftypheicmif1heic")
                }
            }
            RandomAccessFile(input, "r").use {
                assertTrue("a plain HEIC must be eligible", !PhotoCompressionPolicy.embedsMotion(FileChannelSource(it.channel)))
            }
            val motion = media.query(MediaQueries.album("DCIM/TBSeed/MotionPhotos/")).first(MediaQueries::isMotionPhoto)
            Spike.ctx.withMotionBytes(motion) { source ->
                val info = requireNotNull(MotionPhotoParser.parse(source))
                DataOutputStream(FileOutputStream(input, true)).use { file ->
                    file.writeInt(Math.toIntExact(8L + info.videoLength))
                    file.writeBytes("mpvd")
                    MotionPhotoStrip.writeVideo(source, info, file)
                }
            }
            val codec = PhotoCodec(Spike.ctx, PhotoFormat.Jpeg) { _, inspect ->
                RandomAccessFile(input, "r").use { inspect(FileChannelSource(it.channel)) }
            }
            val error = runCatching { codec.compress(original, PhotoPreset.Balanced, out) }.exceptionOrNull()
            assertTrue(error is IOException)
            assertEquals("A Motion Photo cannot be compressed as a still image", error?.message)
            assertEquals(0L, out.length())
        } finally {
            out.delete()
            input.delete()
        }
    }

    @Test
    fun balancedCopiesInTheSameFolderUprightWithTheirDates() = runBlocking {
        Spike.grantMediaRead()
        access.refresh()
        removeOwn(media.query(MediaQuery(folders = setOf(FOLDER))))
        insert("and36_1.jpg", "2024:01:02 03:04:05", ExifInterface.ORIENTATION_NORMAL)
        insert("and36_2.jpg", "2024:02:03 04:05:06", ExifInterface.ORIENTATION_NORMAL)
        insert("and36_3.jpg", "2024:03:04 05:06:07", ExifInterface.ORIENTATION_ROTATE_90)
        val originals = media.query(MediaQuery(folders = setOf(FOLDER), sort = MediaSort.LargestFirst))
        val format = PhotoFormat.choose(deviceEncoderTypes())
        val runner = CompressionRunner(
            Spike.ctx.cacheDir,
            CompressionJournal(db.compression(), db.fingerprints(), media, access),
            db.compression(),
            MediaWriter(Spike.ctx),
            media,
            FingerprintAssetKeyGuard(db.fingerprints(), media, access),
            MediaStoreMutations(Spike.ctx, access, { error("Copy-only asks for no consent") }, db.moves(), FingerprintAssetKeyGuard(db.fingerprints(), media, access), media),
            access,
            MutableStateFlow(true),
            { Long.MAX_VALUE },
            scope,
        ) {}
        val copies = mutableListOf<MediaItem>()
        try {
            assertEquals(3, originals.size)
            assertEquals("The seeded EXIF orientation", 90, originals.single { it.displayName == "and36_3.jpg" }.orientation)
            val encoder = PhotoBatchEncoder(originals.associate { it.key to PhotoPreset.Balanced }, PhotoCodec(Spike.ctx, format)) {
                error("Balanced has no size limit")
            }
            assertEquals(CompressionRunner.Start.Started, runner.start(originals, encoder, replaceOriginals = false))
            withTimeout(300_000) { runner.progress.first { it.phase == CompressionProgress.Phase.Done } }
            val rows = db.compression().history().first()
            copies += media.items(rows.mapNotNull { it.replacementKey }).values
            Spike.log("AND36 format=$format outcomes=${rows.map { it.outcome }}")

            assertEquals(List(3) { CompressionOutcome.Kept }, rows.map { it.outcome })
            assertEquals(List(3) { "balanced" }, rows.map { it.preset })
            for (original in originals) {
                val copy = copies.single { it.key == rows.single { r -> r.originalKey == original.key }.replacementKey }
                Spike.log("AND36 ${original.displayName} ${original.sizeBytes} -> ${copy.displayName} ${copy.sizeBytes} ${copy.mimeType}")
                assertEquals(FOLDER, copy.relativePath)
                assertEquals(format.mimeType, copy.mimeType)
                assertTrue(copy.displayName, copy.displayName.endsWith(if (format == PhotoFormat.Heic) ".heic" else ".jpg"))
                assertTrue(copy.sizeBytes < original.sizeBytes)
                assertEquals(original.dateTakenMs, copy.dateTakenMs)

                val exif = checkNotNull(Spike.cr.openInputStream(copy.uri)).use { ExifInterface(it) }
                assertEquals(ExifInterface(checkNotNull(Spike.cr.openInputStream(original.uri))).getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL), exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL))
                // The pixels are upright, so the copy has no rotation left to apply.
                assertTrue(exif.rotationDegrees == 0)
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                checkNotNull(Spike.cr.openInputStream(copy.uri)).use { BitmapFactory.decodeStream(it, null, bounds) }
                assertEquals(3024, maxOf(bounds.outWidth, bounds.outHeight))
                val portrait = original.orientation == 90
                assertEquals("${copy.displayName} ${bounds.outWidth}x${bounds.outHeight}", portrait, bounds.outHeight > bounds.outWidth)
            }
        } finally {
            removeOwn(originals + copies)
        }
    }

    private companion object {
        const val DB_NAME = "and36-device-test.db"
        const val FOLDER = "Pictures/TBSeed/PhotoCompression/"
    }
}
