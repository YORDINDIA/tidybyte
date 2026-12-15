package com.sakshammittal.tidybyte.feature.cleanup

import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.Build
import androidx.room.Room
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.WorkManager
import com.sakshammittal.tidybyte.app.MainActivity
import com.sakshammittal.tidybyte.core.data.db.CompressionOutcome
import com.sakshammittal.tidybyte.core.data.db.TidyDatabase
import com.sakshammittal.tidybyte.core.data.guard.FingerprintAssetKeyGuard
import com.sakshammittal.tidybyte.core.data.journal.CompressionJournal
import com.sakshammittal.tidybyte.core.media.NoLibraryChanges
import com.sakshammittal.tidybyte.core.media.access.AndroidAccessRepository
import com.sakshammittal.tidybyte.core.media.api.MediaItem
import com.sakshammittal.tidybyte.core.media.api.MediaKind
import com.sakshammittal.tidybyte.core.media.api.MediaQuery
import com.sakshammittal.tidybyte.core.media.mutation.MediaStoreMutations
import com.sakshammittal.tidybyte.core.media.store.MediaStoreRepository
import com.sakshammittal.tidybyte.core.media.write.MediaWriter
import com.sakshammittal.tidybyte.core.work.compression.CompressionProgress
import com.sakshammittal.tidybyte.core.work.compression.CompressionRunner
import com.sakshammittal.tidybyte.core.work.compression.CompressionWorker
import com.sakshammittal.tidybyte.feature.cleanup.common.deviceEncoderTypes
import com.sakshammittal.tidybyte.feature.cleanup.videocompression.Media3Transcoder
import com.sakshammittal.tidybyte.feature.cleanup.videocompression.VideoBatchEncoder
import com.sakshammittal.tidybyte.feature.cleanup.videocompression.VideoPreset
import com.sakshammittal.tidybyte.feature.cleanup.videocompression.videoMimeType
import com.sakshammittal.tidybyte.spike.Spike
import com.sakshammittal.tidybyte.testing.markOnboarded
import kotlin.math.abs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * AND-35 on a device with the `seed.py large` set (1280 x 720 MP4s at 24 Mbit/s with AAC audio in [FOLDER]): the real
 * `Media3Transcoder` at 720p on the smallest one, copy-only, with the app on screen and the real worker. Checks a
 * smaller MP4 in the same folder with its date and an audio track. SP10: logs `SPIKE SP10 ...` with the foreground
 * service type that `dumpsys` shows during the export; on API 35+ it must include `CompressionWorker.SERVICE_TYPE`.
 * Skips without the set. Removes its own copy at the end.
 */
@RunWith(AndroidJUnit4::class)
class VideoCompressionDeviceTest {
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

    /** The track MIME types and the video size of [item], from the file itself. */
    private fun tracks(item: MediaItem): List<MediaFormat> {
        val extractor = MediaExtractor()
        try {
            Spike.cr.openFileDescriptor(item.uri, "r")!!.use { extractor.setDataSource(it.fileDescriptor) }
            return (0 until extractor.trackCount).map(extractor::getTrackFormat)
        } finally {
            extractor.release()
        }
    }

    /** The `dumpsys` lines of WorkManager's service that name its foreground state and type, or null when it is not in the foreground. */
    private fun foregroundLine(): String? {
        val dump = Spike.shell("dumpsys activity services ${Spike.ctx.packageName}/androidx.work.impl.foreground.SystemForegroundService")
        if ("isForeground=true" !in dump) return null
        return dump.lines().filter { "isForeground" in it || "foregroundServiceType" in it || "types=" in it }.joinToString("\n")
    }

    /** The type bits in [line]: hex, with or without `0x`. 0 when none is printed. */
    private fun typeBits(line: String): Int =
        Regex("""(?:types=|foregroundServiceType=)(?:0x)?([0-9a-fA-F]+)""").find(line)?.groupValues?.get(1)?.toInt(16) ?: 0

    @Test
    fun hd720CopyIsSmallerWithAudioInTheForeground() = runBlocking {
        Spike.grantMediaRead()
        access.refresh()
        // The seeded originals by name: a copy left by a killed run is in the folder too.
        val original = media.query(MediaQuery(kind = MediaKind.Video, folders = setOf(FOLDER))).firstOrNull { SEEDED.matches(it.displayName) }
        assumeTrue("Run `seed.py large` first", original != null)
        requireNotNull(original)
        val mime = videoMimeType(deviceEncoderTypes(original.width, original.height))
        val transcoder = Media3Transcoder(Spike.ctx) { width, height -> deviceEncoderTypes(width, height) }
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
        ) { CompressionWorker.enqueue(WorkManager.getInstance(Spike.ctx)) }
        var copy: MediaItem? = null
        // A foreground service starts only while the app is on screen.
        markOnboarded()
        ActivityScenario.launch(MainActivity::class.java).use {
            try {
                val started = System.currentTimeMillis()
                // A row left by a killed earlier run is not this run's: only rows that appear after the start count.
                val earlier = db.compression().history().first().map { it.id }.toSet()
                assertEquals(CompressionRunner.Start.Started, runner.start(listOf(original), VideoBatchEncoder(mapOf(original.key to VideoPreset.Hd720), transcoder), replaceOriginals = false))
                var line: String? = null
                withTimeout(600_000) {
                    while (runner.progress.value.phase != CompressionProgress.Phase.Done) {
                        if (line == null) line = foregroundLine()
                        delay(250)
                    }
                }
                val row = db.compression().history().first().single { it.id !in earlier }
                copy = row.replacementKey?.let { media.items(listOf(it))[it] }
                Spike.log("SP10 api=${Build.VERSION.SDK_INT} dumpsys=[${line?.replace("\n", " | ")}] expected=0x${CompressionWorker.SERVICE_TYPE.toString(16)}")
                Spike.log("AND35 mime=$mime ${original.displayName} ${original.sizeBytes} -> ${copy?.displayName} ${copy?.sizeBytes} in ${System.currentTimeMillis() - started} ms, ${row.outcome}")

                assertEquals(CompressionOutcome.Kept, row.outcome)
                assertEquals("720p", row.preset)
                val saved = checkNotNull(copy) { "No readable copy" }
                assertTrue(saved.sizeBytes < original.sizeBytes)
                assertEquals("video/mp4", saved.mimeType)
                assertTrue(saved.displayName, saved.displayName.endsWith(".mp4"))
                assertEquals(FOLDER, saved.relativePath)
                assertEquals(original.dateTakenMs, saved.dateTakenMs)
                val formats = tracks(saved)
                Spike.log("AND35 tracks=${formats.map { it.getString(MediaFormat.KEY_MIME) }}")
                assertTrue("An audio track", formats.any { it.getString(MediaFormat.KEY_MIME)!!.startsWith("audio/") })
                val video = formats.single { it.getString(MediaFormat.KEY_MIME)!!.startsWith("video/") }
                assertTrue(video.getString(MediaFormat.KEY_MIME), video.getString(MediaFormat.KEY_MIME) in setOf("video/hevc", "video/avc"))
                assertEquals("No scale at the source's own size", 1280 to 720, video.getInteger(MediaFormat.KEY_WIDTH) to video.getInteger(MediaFormat.KEY_HEIGHT))
                // From the file: MediaStore may not have scanned the length of a copy that was just published.
                assertTrue("Same length", abs(video.getLong(MediaFormat.KEY_DURATION) / 1_000 - original.durationMs) < 1_000)
                if (Build.VERSION.SDK_INT >= 35) {
                    assertNotNull("The worker ran in the foreground", line)
                    assertTrue(line, typeBits(checkNotNull(line)) and CompressionWorker.SERVICE_TYPE != 0)
                }
            } finally {
                // The app's own copy, so no consent is needed. The seeded original stays.
                copy?.let { Spike.cr.delete(it.uri, null, null) }
            }
        }
    }

    private companion object {
        const val DB_NAME = "and35-device-test.db"
        const val FOLDER = "Movies/TBSeed/Large/"
        val SEEDED = Regex("""large_\d+_\d+s\.mp4""")
    }
}
