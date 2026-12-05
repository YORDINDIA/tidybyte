package com.sakshammittal.tidybyte.feature.cleanup.smartcategories

import com.sakshammittal.tidybyte.core.analysis.api.AnalysisEngine
import com.sakshammittal.tidybyte.core.analysis.image.ANALYSIS_EDGE
import com.sakshammittal.tidybyte.core.analysis.ml.ContentSignals
import com.sakshammittal.tidybyte.core.analysis.ml.LabelTaxonomy
import com.sakshammittal.tidybyte.core.analysis.ml.PhotoCategory
import com.sakshammittal.tidybyte.core.data.api.ScanRun
import com.sakshammittal.tidybyte.core.media.api.CategorySensitivity
import com.sakshammittal.tidybyte.core.media.api.MediaItem
import com.sakshammittal.tidybyte.core.media.api.ThumbnailLoader
import com.sakshammittal.tidybyte.feature.cleanup.common.SavedItem
import com.sakshammittal.tidybyte.feature.cleanup.common.libraryDigest
import kotlinx.serialization.Serializable

/** The iOS `PhotoCategory` raw value: the Swipe deck key is `smartCategory.<raw>` (PRD §2.1). */
val PhotoCategory.rawValue: String get() = name.replaceFirstChar { it.lowercase() }

/**
 * A photo in one or more categories. [labels] are the normalised labels at or above the scan's floor, kept for search.
 * [analyzed] is false when the image could not be decoded: such a photo is here only for Saved from Apps.
 */
@Serializable
data class CategorizedPhoto(
    val item: SavedItem,
    val categories: Set<PhotoCategory>,
    val labels: Map<String, Float>,
    val analyzed: Boolean,
)

/**
 * A finished scan and the sensitivity it used. [photos] have at least one category. [total] is the photos scanned;
 * [skipped] could not be decoded (iOS `skippedAnalysisCount`).
 */
@Serializable
data class SmartResult(val sensitivity: CategorySensitivity, val photos: List<CategorizedPhoto>, val total: Int, val skipped: Int)

/** Where an interrupted scan stops: the next index in key order. A resume needs the same sensitivity and library. */
@Serializable
data class SmartCheckpoint(
    val sensitivity: CategorySensitivity,
    val library: String,
    val next: Int,
    val photos: List<CategorizedPhoto>,
    val skipped: Int,
)

/** PRD §3.2: a checkpoint (and a progress step) every 10 photos. */
internal const val SMART_CHECKPOINT_EVERY = 10

/**
 * The Smart Categories scan (PRD §3.2, iOS `PhotoCategorizationService.categorize`): every photo in key order, analysed
 * at 512 px. [analyze] returns null when the photo cannot be decoded. The rules are `LabelTaxonomy.categories`.
 */
class SmartCategoriesScanner(private val analyze: suspend (MediaItem, CategorySensitivity) -> ContentSignals?) {
    suspend fun scan(run: ScanRun<SmartCheckpoint>, sensitivity: CategorySensitivity, items: List<MediaItem>): SmartResult {
        val photos = items.filter { !it.isVideo }.sortedBy { it.key }
        val library = libraryDigest(photos)
        val resume = run.resumeFrom?.takeIf { it.sensitivity == sensitivity && it.library == library }
        val found = resume?.photos.orEmpty().toMutableList()
        var skipped = resume?.skipped ?: 0
        for (index in (resume?.next ?: 0) until photos.size) {
            val photo = photos[index]
            val content = analyze(photo, sensitivity)
            if (content == null) skipped++
            val categories = LabelTaxonomy.categories(photo, content, sensitivity)
            // An unreadable photo stays only for its origin bucket (`PhotoCategorizationService.swift:80-97`).
            if (categories.isNotEmpty()) {
                val labels = content?.labels.orEmpty().entries.groupingBy { LabelTaxonomy.normalize(it.key) }.fold(0f) { max, label -> maxOf(max, label.value) }
                found += CategorizedPhoto(SavedItem.of(photo), categories, labels, analyzed = content != null)
            }
            val done = index + 1
            if (done % SMART_CHECKPOINT_EVERY == 0) {
                run.progress(done.toFloat() / photos.size)
                run.checkpoint(SmartCheckpoint(sensitivity, library, done, found.toList(), skipped))
            }
        }
        run.progress(1f)
        return SmartResult(sensitivity, found, photos.size, skipped)
    }

    companion object {
        /** The scanner on the app's engine and loader. Each bitmap is decoded at 512 px and recycled after use. */
        fun of(engine: AnalysisEngine, thumbnails: ThumbnailLoader) = SmartCategoriesScanner { item, sensitivity ->
            thumbnails.decodeForAnalysis(item, ANALYSIS_EDGE)?.let { bitmap ->
                try {
                    ContentSignals(
                        engine.labels(bitmap, sensitivity.confidenceFloor),
                        engine.text(bitmap).coverage,
                        engine.faces(bitmap).largestFaceFraction,
                    )
                } finally {
                    bitmap.recycle()
                }
            }
        }
    }
}
