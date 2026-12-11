package com.sakshammittal.tidybyte.feature.cleanup.photocompression

import com.sakshammittal.tidybyte.core.media.api.MediaQueries
import com.sakshammittal.tidybyte.fakes.forAll
import com.sakshammittal.tidybyte.fakes.nextMediaItems
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/** 52b626f as a property: the list is an ordered subset with no video, motion or animation. */
class PhotoCompressionPolicyPropertyTest {
    @Test
    fun listedIsAnOrderedSubsetOfStills() = forAll { random, _ ->
        val photos = random.nextMediaItems()
        val listed = PhotoCompressionPolicy.listed(photos)
        assertEquals(photos.filter { it in listed }, listed)
        listed.forEach {
            assertFalse(it.isVideo)
            assertFalse(MediaQueries.isMotionPhoto(it))
            assertFalse(PhotoCompressionPolicy.knownAnimationFormat(it))
        }
        // Nothing eligible is left out.
        assertEquals(
            photos.count { !it.isVideo && !MediaQueries.isMotionPhoto(it) && !PhotoCompressionPolicy.knownAnimationFormat(it) },
            listed.size,
        )
    }

    @Test
    fun anUnknownSizeNeverShrinksWithoutShowAll() = forAll { random, _ ->
        random.nextMediaItems().filter { it.sizeBytes == 0L }.forEach { assertFalse(PhotoCompressionPolicy.shrinks(it)) }
    }
}
