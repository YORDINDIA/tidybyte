package com.sakshammittal.tidybyte.core.work.compression

import com.sakshammittal.tidybyte.core.analysis.motion.MotionPhotoFixtures
import com.sakshammittal.tidybyte.core.analysis.motion.MotionPhotoFixtures.ArraySource
import com.sakshammittal.tidybyte.core.data.db.CompressionMediaType
import com.sakshammittal.tidybyte.fakes.mediaItem
import java.io.File
import java.io.IOException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class MotionPhotoEncoderTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test
    fun identity() {
        val encoder = MotionPhotoEncoder { _, _ -> null }
        assertEquals(CompressionMediaType.MotionPhoto, encoder.mediaType)
        assertEquals("still", encoder.preset(mediaItem(1)))
    }

    /** SAFE-10: the still is the original minus the video, so it is smaller by the video length. */
    @Test
    fun writesTheStillWithoutTheVideo() = runTest {
        val video = MotionPhotoFixtures.video(40)
        val file = MotionPhotoFixtures.pixelFile(video)
        val encoder = MotionPhotoEncoder { _, block -> block(ArraySource(file)) }
        val out = File(tmp.newFolder(), "still.jpg")
        val result = encoder.encode(mediaItem(1), out)
        assertEquals(EncodeResult("image/jpeg"), result)
        assertEquals((file.size - video.size).toLong(), out.length())
        assertNull(MotionPhotoFixtures.parse(out.readBytes()))
    }

    @Test
    fun aFileThatIsNoLongerAMotionPhotoIsSkipped() = runTest {
        val encoder = MotionPhotoEncoder { _, block -> block(ArraySource(MotionPhotoFixtures.jpeg(null))) }
        val out = File(tmp.newFolder(), "still.jpg")
        assertNull(encoder.encode(mediaItem(1), out))
        assertEquals(0L, out.length())
    }

    @Test
    fun anOriginalThatCannotBeOpenedFailsTheItem() {
        val encoder = MotionPhotoEncoder { _, _ -> throw IOException("no file") }
        val out = File(tmp.newFolder(), "still.jpg")
        assertThrows(IOException::class.java) { runBlocking { encoder.encode(mediaItem(1), out) } }
    }
}
