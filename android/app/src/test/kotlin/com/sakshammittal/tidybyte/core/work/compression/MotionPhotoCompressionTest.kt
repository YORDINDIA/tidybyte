package com.sakshammittal.tidybyte.core.work.compression

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sakshammittal.tidybyte.core.analysis.motion.MotionPhotoFixtures
import com.sakshammittal.tidybyte.core.analysis.motion.MotionPhotoFixtures.ArraySource
import com.sakshammittal.tidybyte.core.data.db.CompressionOutcome.Failed
import com.sakshammittal.tidybyte.core.data.db.CompressionOutcome.Kept
import com.sakshammittal.tidybyte.core.data.db.CompressionOutcome.Pending
import com.sakshammittal.tidybyte.core.data.db.CompressionOutcome.Skipped
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.GraphicsMode

/** The motion still through the real [CompressionRunner] on the W4-C fakes. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MotionPhotoCompressionTest {
    private val f = CompressionFixture()
    // A video much larger than the still's EXIF, so the copy is smaller than the original, as on a real device.
    private val video = MotionPhotoFixtures.video(200_000)
    private val motion = MotionPhotoFixtures.pixelFile(video)

    @After
    fun tearDown() = f.close()

    /** Seeds one Motion Photo whose file holds the synthetic bytes, and reports [sizeBytes] as its size. */
    private fun seedMotion(sizeBytes: Long) = runBlocking {
        f.seed(f.photo(1, sizeBytes)).single().also { f.store.files.getValue(it.key).writeBytes(motion) }
    }

    /** The still encoder, reading the original bytes the fake store holds. */
    private fun encoder() = MotionPhotoEncoder { item, block -> block(ArraySource(f.store.files.getValue(item.key).readBytes())) }

    /**
     * SAFE-10: the still is the original minus the video, so it is smaller and is saved. The encoder removes the video
     * exactly (MotionPhotoEncoderTest). The runner then writes the EXIF dates, which adds a few tens of bytes, so the
     * saved copy is smaller by the video length less that growth.
     */
    @Test
    fun safe10_aStillSmallerThanTheOriginalIsSaved() = runBlocking {
        val item = seedMotion(sizeBytes = motion.size.toLong())
        val runner = f.runner()
        runner.start(listOf(item), encoder(), replaceOriginals = false)
        f.settle(runner)
        val row = f.rows().single()
        assertEquals(Kept, row.outcome)
        val copy = checkNotNull(row.replacementKey)
        val saved = f.repo.items(listOf(copy)).getValue(copy).sizeBytes
        assertTrue("Copy of ${saved} bytes is not smaller by the video length", motion.size - saved > video.size - 1_000)
    }

    /** SAFE-10: a still that is not smaller than the original is never saved, and nothing is trashed. */
    @Test
    fun safe10_aStillNotSmallerThanTheOriginalIsNeverSaved() = runBlocking {
        val item = seedMotion(sizeBytes = 10)
        val runner = f.runner()
        runner.start(listOf(item), encoder(), replaceOriginals = true)
        f.settle(runner)
        assertEquals(listOf(Skipped), f.rows().map { it.outcome })
        assertTrue(f.mutations.calls.isEmpty())
        assertTrue(f.store.deleted.isEmpty())
    }

    /**
     * SAFE-11: the process dies after markSaveAttempted, before the copy is inserted. The next launch reconciles the
     * row to Failed. The original is not trashed and not deleted, and no Pending row is left.
     */
    @Test
    fun safe11_aMotionConvertKilledAfterSaveAttemptedLeavesTheOriginal() = runBlocking {
        val item = seedMotion(sizeBytes = motion.size.toLong())
        f.store.onWrite = { if (it == "insert") throw Kill() }
        val runner = f.runner()
        runner.start(listOf(item), encoder(), replaceOriginals = true)
        f.awaitDeath()
        f.settle(runner)
        f.runner().reconcile()

        val row = f.rows().single()
        assertTrue(row.saveAttempted)
        assertEquals(Failed, row.outcome)
        assertTrue(f.rows().none { it.outcome == Pending })
        assertEquals(0, f.trashed(item.key))
        assertTrue(f.mutations.calls.isEmpty())
        assertTrue(f.store.deleted.isEmpty())
    }
}
