package com.sakshammittal.tidybyte.feature.cleanup.motionphotos

import android.net.Uri
import android.util.Log
import androidx.media3.common.C
import androidx.media3.common.MediaItem as Media3MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.exoplayer.ExoPlayer
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.sakshammittal.tidybyte.core.analysis.motion.FileChannelSource
import com.sakshammittal.tidybyte.core.analysis.motion.MotionPhotoParser
import com.sakshammittal.tidybyte.core.analysis.motion.MotionPhotoStrip
import com.sakshammittal.tidybyte.core.analysis.motion.withMotionBytes
import com.sakshammittal.tidybyte.core.data.db.TidyDatabase
import com.sakshammittal.tidybyte.core.media.NoLibraryChanges
import com.sakshammittal.tidybyte.core.media.api.MediaQueries
import com.sakshammittal.tidybyte.core.media.store.MediaStoreRepository
import com.sakshammittal.tidybyte.core.work.compression.MotionPhotoEncoder
import com.sakshammittal.tidybyte.spike.Spike
import java.io.File
import java.io.RandomAccessFile
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Before
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
/**
 * AND-34 on a device (SP11, SP13). It runs against the seeded Motion Photo that `scripts/fixtures/seed.py` writes to
 * `DCIM/TBSeed/MotionPhotos/`. It checks the parser, that ExoPlayer reports a video track for the extracted video, that the
 * still is smaller by the video length with no motion left, and the SP13 ExifInterface write. The trash dialog is a manual
 * QA step, because the system shows it. Logs `SPIKE SP11` and `SPIKE SP13` lines. Not run in this change.
 */
@RunWith(AndroidJUnit4::class)
class MotionPhotoConvertDeviceTest {
    private val db = Room.databaseBuilder(Spike.ctx, TidyDatabase::class.java, DB_NAME).build()
    private val media = MediaStoreRepository(Spike.ctx, db.moves(), NoLibraryChanges)

    @Before
    fun grantMediaRead() = Spike.grantMediaRead()

    @After
    fun tearDown() {
        db.close()
        Spike.ctx.deleteDatabase(DB_NAME)
    }

    @Test
    fun parsesPlaysAndStripsTheSeededMotionPhoto(): Unit = runBlocking {
        val item = withTimeout(30_000) {
            media.query(MediaQueries.photos).first { MediaQueries.isMotionPhoto(it) && it.relativePath.startsWith(SEED_FOLDER) }
        }
        val found = Spike.ctx.withMotionBytes(item) { MotionPhotoParser.parse(it) }
        assertNotNull("parser finds the video", found)
        val info = found!!
        Log.i(TAG, "SPIKE SP11 video=${info.videoLength} offsetFromEnd=${info.videoOffsetFromEnd} timestampUs=${info.presentationTimestampUs}")

        // The extracted video plays with a video track.
        val preview = File(Spike.ctx.cacheDir, "motion_preview.mp4")
        Spike.ctx.withMotionBytes(item) { source -> preview.outputStream().use { MotionPhotoStrip.writeVideo(source, info, it) } }
        assertEquals(info.videoLength, preview.length())
        assertTrue("ExoPlayer reports a video track", hasVideoTrack(preview))

        // The still copy: the file is smaller by the video, and no motion is left.
        val still = File(Spike.ctx.cacheDir, "motion_still.jpg")
        MotionPhotoEncoder.forContext(Spike.ctx).encode(item, still)
        assertEquals(item.sizeBytes - info.videoLength, still.length())
        assertNull("no video left in the still", parseFile(still))
        Log.i(TAG, "SPIKE SP11 still=${still.length()} original=${item.sizeBytes}")

        // SP13: the ExifInterface write, on the same source.
        val viaExif = File(Spike.ctx.cacheDir, "motion_still_exif.jpg")
        Spike.ctx.withMotionBytes(item) { source -> MotionPhotoStrip.writeWithExifInterface(source, info, viaExif) }
        assertNull("ExifInterface variant leaves no motion", parseFile(viaExif))
        Log.i(TAG, "SPIKE SP13 exifInterfaceStill=${viaExif.length()}")
    }

    private fun parseFile(file: File) = RandomAccessFile(file, "r").use { MotionPhotoParser.parse(FileChannelSource(it.channel)) }

    /** True when ExoPlayer reports a video track for [file]. The player lives on the main thread. */
    private fun hasVideoTrack(file: File): Boolean {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val latch = CountDownLatch(1)
        var found = false
        var player: ExoPlayer? = null
        instrumentation.runOnMainSync {
            player = ExoPlayer.Builder(Spike.ctx).build().also { p ->
                p.addListener(object : Player.Listener {
                    override fun onTracksChanged(tracks: Tracks) {
                        found = tracks.groups.any { it.type == C.TRACK_TYPE_VIDEO }
                        latch.countDown()
                    }

                    override fun onPlayerError(error: PlaybackException) {
                        latch.countDown()
                    }
                })
                p.setMediaItem(Media3MediaItem.fromUri(Uri.fromFile(file)))
                p.prepare()
            }
        }
        latch.await(20, TimeUnit.SECONDS)
        instrumentation.runOnMainSync { player?.release() }
        return found
    }

    private companion object {
        const val TAG = "SPIKE"
        const val DB_NAME = "motion-device-test.db"
        const val SEED_FOLDER = "DCIM/TBSeed/MotionPhotos/"
    }
}
