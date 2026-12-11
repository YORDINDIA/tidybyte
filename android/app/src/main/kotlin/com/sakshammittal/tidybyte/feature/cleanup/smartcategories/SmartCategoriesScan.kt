package com.sakshammittal.tidybyte.feature.cleanup.smartcategories

import android.os.Trace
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
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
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

/** Photos decoded and labelled at once. shortcut: fixed at 4, calibrate on a device (W7-C bug 3 timing is QA's). */
internal const val SMART_PARALLEL = 4

/**
 * The Smart Categories scan (PRD §3.2, iOS `PhotoCategorizationService.categorize`): every photo in key order, analysed
 * at 512 px. [analyze] returns null when the photo cannot be decoded. The rules are `LabelTaxonomy.categories`.
 */
class SmartCategoriesScanner(private val analyze: suspend (MediaItem, CategorySensitivity) -> ContentSignals?) {
    private data class WarmResult(val library: String, val epoch: Int, val result: SmartResult)

    // Keep one complete result per screen instance in memory. Never keep media pixels or a partial-permission result.
    @Volatile private var warmResult: WarmResult? = null

    suspend fun scan(
        run: ScanRun<SmartCheckpoint>,
        sensitivity: CategorySensitivity,
        items: List<MediaItem>,
        fullAccessEpoch: Int? = null,
    ): SmartResult = traceSmart("TidyByte.Smart.scan") { scanPhotos(run, sensitivity, items, fullAccessEpoch) }

    private suspend fun scanPhotos(
        run: ScanRun<SmartCheckpoint>,
        sensitivity: CategorySensitivity,
        items: List<MediaItem>,
        fullAccessEpoch: Int?,
    ): SmartResult {
        val photos = traceSmart("TidyByte.Smart.sort") { items.filterNot { it.isVideo }.sortedBy { it.key } }
        val library = traceSmart("TidyByte.Smart.digest") { libraryDigest(photos) }
        val previous = warmResult
        if (fullAccessEpoch != null && previous != null && previous.epoch == fullAccessEpoch &&
            previous.library == library && previous.result.sensitivity == sensitivity
        ) {
            run.progress(1f)
            return previous.result
        }
        warmResult = null
        val resume = run.resumeFrom?.takeIf {
            it.sensitivity == sensitivity && it.library == library &&
                it.next in 0..photos.size && it.skipped in 0..it.next && it.photos.size <= it.next
        }
        val found = resume?.photos.orEmpty().toMutableList()
        var skipped = resume?.skipped ?: 0
        val gate = Semaphore(SMART_PARALLEL)
        for (chunk in (resume?.next ?: 0) until photos.size step SMART_CHECKPOINT_EVERY) {
            val end = minOf(chunk + SMART_CHECKPOINT_EVERY, photos.size)
            // Up to SMART_PARALLEL photos decode and label at once. The results are applied in key order below.
            val contents = coroutineScope {
                (chunk until end).map { index -> async { gate.withPermit { analyze(photos[index], sensitivity) } } }.awaitAll()
            }
            contents.forEachIndexed { offset, content ->
                val photo = photos[chunk + offset]
                if (content == null) skipped++
                val categories = LabelTaxonomy.categories(photo, content, sensitivity)
                // An unreadable photo stays only for its origin bucket (`PhotoCategorizationService.swift:80-97`).
                if (categories.isNotEmpty()) {
                    val labels = content?.labels.orEmpty().entries.groupingBy { LabelTaxonomy.normalize(it.key) }.fold(0f) { max, label -> maxOf(max, label.value) }
                    found += CategorizedPhoto(SavedItem.of(photo), categories, labels, analyzed = content != null)
                }
            }
            if (end % SMART_CHECKPOINT_EVERY == 0) {
                run.progress(end.toFloat() / photos.size)
                traceSmart("TidyByte.Smart.checkpoint") {
                    run.checkpoint(SmartCheckpoint(sensitivity, library, end, found.toList(), skipped))
                }
            }
        }
        run.progress(1f)
        return SmartResult(sensitivity, found, photos.size, skipped).also { result ->
            // If a decode failed, a subsequent Scan Again must retry the file rather than count it as a warm hit.
            if (fullAccessEpoch != null && result.skipped == 0) warmResult = WarmResult(library, fullAccessEpoch, result)
        }
    }

    companion object {
        /** The scanner on the app's engine and loader. Each bitmap is decoded at 512 px and recycled after use. */
        fun of(engine: AnalysisEngine, thumbnails: ThumbnailLoader) = SmartCategoriesScanner { item, sensitivity ->
            traceSmart("TidyByte.Smart.decode") { thumbnails.decodeForAnalysis(item, ANALYSIS_EDGE) }?.let { bitmap ->
                try {
                    val labels = traceSmart("TidyByte.Smart.labels") { engine.labels(bitmap, sensitivity.confidenceFloor) }
                    val text = traceSmart("TidyByte.Smart.text") { engine.text(bitmap) }
                    // A failed recognition is not "no text": the photo is unreadable, as iOS (`wasAnalyzed = result.succeeded`).
                    if (!text.succeeded) {
                        null
                    } else {
                        ContentSignals(labels, text.coverage, traceSmart("TidyByte.Smart.faces") { engine.faces(bitmap).largestFaceFraction })
                    }
                } finally {
                    bitmap.recycle()
                }
            }
        }
    }
}

private val smartTraceCookie = AtomicInteger()

/** Opt-in Android system tracing. Async sections survive suspension and contain no media metadata. */
private suspend fun <T> traceSmart(name: String, block: suspend () -> T): T {
    if (!Trace.isEnabled()) return block()
    val cookie = smartTraceCookie.getAndIncrement()
    Trace.beginAsyncSection(name, cookie)
    return try {
        block()
    } finally {
        Trace.endAsyncSection(name, cookie)
    }
}
