package com.sakshammittal.tidybyte.core.analysis.quality

import com.sakshammittal.tidybyte.core.analysis.image.Exposure
import com.sakshammittal.tidybyte.core.analysis.image.ImageQuality
import com.sakshammittal.tidybyte.core.media.api.BlurSensitivity
import com.sakshammittal.tidybyte.fakes.forAll
import com.sakshammittal.tidybyte.fakes.nextMediaItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** faf7ff9 (exposure wins over blur) and SAFE-05 (a favorite never gets a review reason) as properties. */
class ReviewReasonPropertyTest {
    @Test
    fun exposureWinsOverBlurWhateverTheVariance() = forAll { random, _ ->
        val quality = ImageQuality(
            random.nextFloat() * 400,
            Exposure(random.nextFloat(), random.nextFloat(), random.nextFloat()),
            BlurSensitivity.entries.random(random),
        )
        val reason = imageReason(quality) { random.nextFloat() }
        when {
            quality.isTooDark -> assertEquals(ReviewReason.Dark, reason)
            quality.isOverexposed -> assertEquals(ReviewReason.Bright, reason)
            quality.isBlurry -> assertEquals(ReviewReason.Blurry, reason)
        }
    }

    @Test
    fun aFavoriteNeverGetsAReason() = forAll { random, _ ->
        val item = random.nextMediaItem(1).copy(isFavorite = true)
        assertNull(reviewReason(item, random.nextLong(1, 1_000_000_000)) { ReviewReason.Blurry })
    }
}
