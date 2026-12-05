package com.sakshammittal.tidybyte.feature.cleanup.textphotos

import androidx.annotation.StringRes
import com.sakshammittal.tidybyte.R
import com.sakshammittal.tidybyte.core.analysis.api.AnalysisEngine
import com.sakshammittal.tidybyte.core.analysis.api.TextAmount
import com.sakshammittal.tidybyte.core.data.api.ScanRun
import com.sakshammittal.tidybyte.core.data.db.AssetFingerprint
import com.sakshammittal.tidybyte.core.media.api.MediaItem
import com.sakshammittal.tidybyte.core.media.api.MediaQueries
import com.sakshammittal.tidybyte.core.media.api.ThumbnailLoader
import com.sakshammittal.tidybyte.feature.cleanup.common.ItemSort
import com.sakshammittal.tidybyte.feature.cleanup.common.SavedItem
import com.sakshammittal.tidybyte.feature.cleanup.duplicates.libraryDigest
import java.time.Instant
import java.time.ZoneId
import kotlinx.serialization.Serializable

/** iOS `TextPhotoAge`. [raw] is the iOS raw value, which the deck key carries. */
enum class TextPhotoAge(val raw: String, @param:StringRes val label: Int) {
    TwoWeeks("twoWeeks", R.string.older_than_2_weeks),
    OneMonth("oneMonth", R.string.older_than_1_month),
    ThreeMonths("threeMonths", R.string.older_than_3_months),
    OneYear("oneYear", R.string.older_than_1_year);

    /** Photos dated on or before this moment are old enough: calendar arithmetic in [zone], as iOS `cutoff(from:)`. */
    fun cutoffMs(nowMs: Long, zone: ZoneId = ZoneId.systemDefault()): Long {
        val now = Instant.ofEpochMilli(nowMs).atZone(zone)
        val cutoff = when (this) {
            TwoWeeks -> now.minusDays(14)
            OneMonth -> now.minusMonths(1)
            ThreeMonths -> now.minusMonths(3)
            OneYear -> now.minusYears(1)
        }
        return cutoff.toInstant().toEpochMilli()
    }

    /** The saved swipe deck of this age (PRD §2.1). */
    val deckKey: String get() = "textPhotos.$raw"
}

/** iOS `TextPhotoPolicy` and `TextPhotosViewModel.visible`, kept pure for tests. */
object TextPhotoPolicy {
    /** The scan reads photos at least this old: the youngest age. */
    val scanAge = TextPhotoAge.TwoWeeks

    /** iOS: results start a month back, oldest first. */
    val defaultAge = TextPhotoAge.OneMonth
    val defaultSort = ItemSort.Oldest
    val sorts = listOf(ItemSort.Oldest, ItemSort.Newest, ItemSort.Largest)

    /** The 1024 px analysis image of iOS (`TextPhotosViewModel.swift:311`). */
    const val ANALYSIS_EDGE = 1024

    /** Photos at least [scanAge] old at [scannedAtMs], not screenshots, not favorites (iOS `isCandidate`). */
    fun candidates(scannedAtMs: Long, zone: ZoneId = ZoneId.systemDefault()) =
        MediaQueries.textPhotoCandidates(scanAge.cutoffMs(scannedAtMs, zone))

    /** The photos shown for [age] against the scan's own time, in [sort] (iOS `visible`). */
    fun visible(photos: List<MediaItem>, age: TextPhotoAge, scannedAtMs: Long, sort: ItemSort, zone: ZoneId = ZoneId.systemDefault()): List<MediaItem> {
        val cutoff = age.cutoffMs(scannedAtMs, zone)
        return sort.sort(photos.filter { it.dateMs <= cutoff })
    }

    /**
     * True when a saved photo must leave the result (iOS `restoreSavedScan`): another file now (the delete guard's
     * fingerprint differs, so its text may differ), now a favorite, or now a screenshot. Not `GENERATION_MODIFIED`: a
     * trash and a Restore change it too. [now] is null when the library did not return it: that means gone only under
     * [fullAccess] (SAFE-17).
     */
    fun isStale(saved: MediaItem, now: MediaItem?, fullAccess: Boolean): Boolean =
        if (now == null) fullAccess else AssetFingerprint.of(now) != AssetFingerprint.of(saved) || now.isFavorite || MediaQueries.isScreenshot(now)
}

/** A finished scan: the text photos as the scan saw them, and the photos it could not load or read. */
@Serializable
data class TextPhotoResult(val scannedAtMs: Long, val photos: List<SavedItem>, val skipped: Int, val failed: Int)

/**
 * Where an interrupted scan stops. [library] is [libraryDigest] of the candidates: a resume needs the same set (iOS
 * compares `candidateIds`). A resumed scan keeps its first [scannedAtMs] (iOS `scanDate = resume.scanDate`).
 */
@Serializable
data class TextPhotoCheckpoint(
    val scannedAtMs: Long,
    val library: String,
    val next: Int,
    val photos: List<SavedItem>,
    val skipped: Int,
    val failed: Int,
)

private const val CHECKPOINT_EVERY = 10

/**
 * The text scan (iOS `TextPhotosViewModel.startScan`). [read] gives the text of one item: null when the image cannot be
 * loaded (skipped), `succeeded = false` when recognition failed (failed).
 */
class TextPhotoScanner(private val read: suspend (MediaItem) -> TextAmount?) {
    /** [candidates] come from [TextPhotoPolicy.candidates] at [nowMs], so a resume never misses a photo that aged in. */
    suspend fun scan(run: ScanRun<TextPhotoCheckpoint>, nowMs: Long, candidates: List<MediaItem>): TextPhotoResult {
        // The cursor indexes this order; the digest ignores order, so sort by key to make both agree.
        val items = candidates.sortedBy { it.key }
        val library = libraryDigest(items)
        val resume = run.resumeFrom?.takeIf { it.library == library }
        val scannedAtMs = resume?.scannedAtMs ?: nowMs
        val photos = resume?.photos.orEmpty().toMutableList()
        var skipped = resume?.skipped ?: 0
        var failed = resume?.failed ?: 0
        for (i in (resume?.next ?: 0) until items.size) {
            val item = items[i]
            val amount = read(item)
            when {
                amount == null -> skipped++
                !amount.succeeded -> failed++
                amount.isTextHeavy -> photos += SavedItem.of(item)
            }
            run.progress((i + 1f) / items.size)
            if ((i + 1) % CHECKPOINT_EVERY == 0) {
                run.checkpoint(TextPhotoCheckpoint(scannedAtMs, library, i + 1, photos.toList(), skipped, failed))
            }
        }
        run.progress(1f)
        return TextPhotoResult(scannedAtMs, photos, skipped, failed)
    }

    companion object {
        /** The scanner on the app's engine and loader. Each bitmap is recycled after use. */
        fun of(engine: AnalysisEngine, thumbnails: ThumbnailLoader) = TextPhotoScanner { item ->
            thumbnails.decodeForAnalysis(item, TextPhotoPolicy.ANALYSIS_EDGE)?.let { bitmap ->
                try {
                    engine.text(bitmap)
                } finally {
                    bitmap.recycle()
                }
            }
        }
    }
}
