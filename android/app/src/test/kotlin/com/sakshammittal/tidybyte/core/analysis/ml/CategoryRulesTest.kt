package com.sakshammittal.tidybyte.core.analysis.ml

import com.sakshammittal.tidybyte.core.media.api.CategorySensitivity
import com.sakshammittal.tidybyte.fakes.mediaItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CategoryRulesTest {
    private val camera = mediaItem(1, displayName = "PXL_20240101_120000000.jpg", relativePath = "DCIM/Camera/")
    private val screenshot = mediaItem(2, displayName = "Screenshot_20240101.png", relativePath = "Pictures/Screenshots/")
    private val whatsApp = mediaItem(3, displayName = "IMG-20240101-WA0001.jpg", relativePath = "Pictures/WhatsApp/")

    private fun signals(labels: Map<String, Float> = emptyMap(), text: Float = 0f, face: Float = 0f) = ContentSignals(labels, text, face)

    private fun categories(item: com.sakshammittal.tidybyte.core.media.api.MediaItem, content: ContentSignals?) =
        LabelTaxonomy.categories(item, content, CategorySensitivity.Balanced)

    @Test
    fun textCoverageThresholdPerStrictness() {
        // `VisionAnalysisService.swift:77-91`: 0.18 Strict, 0.12 Balanced, 0.08 Broad, at or above.
        for ((sensitivity, threshold) in listOf(
            CategorySensitivity.Strict to 0.18f,
            CategorySensitivity.Balanced to 0.12f,
            CategorySensitivity.Broad to 0.08f,
        )) {
            assertTrue(sensitivity.name, LabelTaxonomy.isTextHeavy(threshold, sensitivity))
            assertFalse(sensitivity.name, LabelTaxonomy.isTextHeavy(threshold - 0.001f, sensitivity))
        }
        assertEquals(setOf(PhotoCategory.Other), LabelTaxonomy.categories(camera, signals(text = 0.15f), CategorySensitivity.Strict))
        assertEquals(setOf(PhotoCategory.Documents), LabelTaxonomy.categories(camera, signals(text = 0.15f), CategorySensitivity.Balanced))
    }

    @Test
    fun aTextHeavyScreenshotIsAMemeAndAnyOtherPhotoADocument() {
        assertEquals(setOf(PhotoCategory.Memes), categories(screenshot, signals(text = 0.5f)))
        assertEquals(setOf(PhotoCategory.Documents), categories(camera, signals(text = 0.5f)))
    }

    @Test
    fun selfieRuleIsTheLargestFaceAtATenth() {
        assertEquals(setOf(PhotoCategory.Selfies), categories(camera, signals(face = 0.10f)))
        assertEquals(setOf(PhotoCategory.Other), categories(camera, signals(face = 0.099f)))
    }

    @Test
    fun labelsMapToTheirBuckets() {
        assertEquals(setOf(PhotoCategory.Pets, PhotoCategory.Nature), categories(camera, signals(mapOf("Dog" to 0.8f, "Beach" to 0.4f, "Team" to 0.9f))))
    }

    @Test
    fun savedFromAppsNeedsNoImage() {
        assertEquals(setOf(PhotoCategory.SavedFromApps), categories(whatsApp, null))
        assertEquals(emptySet<PhotoCategory>(), categories(camera, null))
    }

    @Test
    fun otherIsAnAnalysedPhotoWithNoBucket() {
        assertEquals(setOf(PhotoCategory.Other), categories(camera, signals(mapOf("Team" to 0.9f))))
        // `PhotoCategorizationService.swift:97`: the origin bucket counts, so this photo is not Other.
        assertEquals(setOf(PhotoCategory.SavedFromApps), categories(whatsApp, signals()))
    }

    @Test
    fun videosHaveNoCategory() {
        val video = mediaItem(4, displayName = "VID-20240101-WA0001.mp4", relativePath = "Pictures/WhatsApp/", mimeType = "video/mp4")
        assertEquals(emptySet<PhotoCategory>(), categories(video, signals(mapOf("Dog" to 0.9f))))
    }

    @Test
    fun everyCategoryIsReachable() {
        val reached = listOf(
            categories(screenshot, signals(text = 0.5f)),
            categories(camera, signals(mapOf("Receipt" to 0.9f, "Pizza" to 0.9f, "Cat" to 0.9f, "Forest" to 0.9f), face = 0.2f)),
            categories(whatsApp, null),
            categories(camera, signals()),
        ).flatten().toSet()
        assertEquals(PhotoCategory.entries.toSet(), reached)
    }
}
