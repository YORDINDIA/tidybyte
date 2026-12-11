package com.sakshammittal.tidybyte.feature.cleanup.photocompression

import com.sakshammittal.tidybyte.core.media.api.MediaQueries
import com.sakshammittal.tidybyte.fakes.forAll
import com.sakshammittal.tidybyte.fakes.nextMediaItems
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/** 52b626f and COMP-16 as properties: the list is an ordered subset with no video, motion, animation or done key. */
class PhotoCompressionPolicyPropertyTest {
    @Test
    fun listedIsAnOrderedSubsetOfStillsNotDone() = forAll { random, _ ->
        val photos = random.nextMediaItems()
        val done = photos.filter { random.nextInt(4) == 0 }.map { it.key }.toSet()
        val listed = PhotoCompressionPolicy.listed(photos, done)
        assertEquals(photos.filter { it in listed }, listed)
        listed.forEach {
            assertFalse(it.isVideo)
            assertFalse(MediaQueries.isMotionPhoto(it))
            assertFalse(PhotoCompressionPolicy.knownAnimationFormat(it))
            assertFalse(it.key in done)
        }
        // Nothing eligible is left out.
        assertEquals(
            photos.count { !it.isVideo && !MediaQueries.isMotionPhoto(it) && !PhotoCompressionPolicy.knownAnimationFormat(it) && it.key !in done },
            listed.size,
        )
    }

    @Test
    fun anUnknownSizeNeverShrinksWithoutShowAll() = forAll { random, _ ->
        random.nextMediaItems().filter { it.sizeBytes == 0L }.forEach { assertFalse(PhotoCompressionPolicy.shrinks(it)) }
    }
}
