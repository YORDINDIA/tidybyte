package com.sakshammittal.tidybyte.core.analysis.ml

import android.graphics.Rect
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sakshammittal.tidybyte.core.analysis.api.FaceSummary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class FaceSummaryTest {
    @Test
    fun noFace() {
        assertEquals(FaceSummary(count = 0, largestFaceFraction = 0f, minEyeOpenProbability = null), faceSummary(emptyList(), 100, 100))
    }

    @Test
    fun largestFaceAndLowestEyeOverAllFaces() {
        val faces = listOf(
            FaceBox(Rect(0, 0, 20, 20), leftEyeOpen = 0.9f, rightEyeOpen = 0.6f),
            FaceBox(Rect(50, 50, 90, 80), leftEyeOpen = 0.95f, rightEyeOpen = null),
        )
        val summary = faceSummary(faces, 100, 100)
        assertEquals(2, summary.count)
        assertEquals(0.12f, summary.largestFaceFraction, 1e-6f)
        assertEquals(0.6f, summary.minEyeOpenProbability)
    }

    @Test
    fun noEyeValueIsNull() {
        assertNull(faceSummary(listOf(FaceBox(Rect(0, 0, 10, 10), null, null)), 100, 100).minEyeOpenProbability)
    }

    @Test
    fun aBoxOverTheEdgeCountsOnlyInside() {
        assertEquals(0.25f, faceSummary(listOf(FaceBox(Rect(-50, -50, 50, 50), null, null)), 100, 100).largestFaceFraction)
    }
}
