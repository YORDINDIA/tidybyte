package com.sakshammittal.tidybyte.feature.cleanup.textphotos

import com.sakshammittal.tidybyte.fakes.forAll
import com.sakshammittal.tidybyte.fakes.nextMediaItem
import com.sakshammittal.tidybyte.fakes.mediaItem
import org.junit.Assert.assertEquals
import org.junit.Test

/** 52902ea: a trash and Restore bumps GENERATION_MODIFIED only, and that must never drop a saved text photo. */
class TextPhotoStalePropertyTest {
    @Test
    fun stalenessDoesNotDependOnTheGeneration() = forAll { random, _ ->
        val saved = random.nextMediaItem(1)
        val now = if (random.nextInt(5) == 0) null else saved.copy(generationModified = random.nextLong(0, 1_000_000))
        val full = random.nextBoolean()
        assertEquals(
            TextPhotoPolicy.isStale(saved, now?.copy(generationModified = saved.generationModified), full),
            TextPhotoPolicy.isStale(saved, now, full),
        )
        if (now == null) assertEquals(full, TextPhotoPolicy.isStale(saved, null, full))
    }
}
