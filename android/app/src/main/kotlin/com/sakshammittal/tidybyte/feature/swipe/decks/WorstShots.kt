package com.sakshammittal.tidybyte.feature.swipe.decks

import android.os.Trace
import com.sakshammittal.tidybyte.core.analysis.api.AnalysisEngine
import com.sakshammittal.tidybyte.core.analysis.api.TextAmount
import com.sakshammittal.tidybyte.core.analysis.image.ANALYSIS_EDGE
import com.sakshammittal.tidybyte.core.analysis.image.GrayBuffer
import com.sakshammittal.tidybyte.core.analysis.image.exposure
import com.sakshammittal.tidybyte.core.analysis.image.grayBuffer
import com.sakshammittal.tidybyte.core.analysis.image.laplacianVariance
import com.sakshammittal.tidybyte.core.analysis.quality.LOW_QUALITY_SCORE
import com.sakshammittal.tidybyte.core.analysis.quality.WorstShot
import com.sakshammittal.tidybyte.core.analysis.quality.isUtility
import com.sakshammittal.tidybyte.core.analysis.quality.qualityScore
import com.sakshammittal.tidybyte.core.data.scan.SavedScanStore
import com.sakshammittal.tidybyte.core.media.api.CategorySensitivity
import com.sakshammittal.tidybyte.core.media.api.MediaItem
import com.sakshammittal.tidybyte.core.media.api.MediaQueries
import com.sakshammittal.tidybyte.core.media.api.ThumbnailLoader
import com.sakshammittal.tidybyte.feature.swipe.deck.DeckCard
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer

/** What one photo scores: Q of PRD §2.11, and whether it is a utility photo (documents or text-heavy). */
@Serializable
data class PhotoScore(val score: Float, val utility: Boolean)

/** A cached [PhotoScore] tagged with the MediaStore row fingerprint. */
@Serializable
data class CachedScore(val fingerprint: String, val photo: PhotoScore)

/** Candidates of Worst Shots: one frame per burst, no favorites, no screenshots (iOS `isWorstShotCandidate`). */
internal fun worstShotCandidates(cards: List<DeckCard>): List<MediaItem> =
    cards.map { it.item }.filterNot { it.isFavorite || MediaQueries.isScreenshot(it) }

/** The engine's answers for one photo. Asked only for a photo that may be worst (see [scorePhoto]). */
internal data class PhotoChecks(val labels: Collection<String>, val text: TextAmount, val minEyeOpen: Float?)

/**
 * The score of one photo from its luma. Q = 0.5·S + 0.3·E + 0.2·F with F ≥ 0, so Q is at least the score with F = 0.
 * When that bound is at or above [LOW_QUALITY_SCORE] the photo is not worst, and [checks] does not run. Such a photo
 * scores that bound, not its exact Q, and is not a utility photo. The result is the same as the exact score for every
 * worst photo, because only a photo below the edge runs [checks].
 */
internal suspend fun scorePhoto(gray: GrayBuffer, checks: suspend () -> PhotoChecks): PhotoScore {
    val lap = laplacianVariance(gray.luma, gray.width, gray.height)
    val expo = exposure(gray.luma)
    val bound = qualityScore(lap, expo, 0f)
    if (!mayBeWorst(bound)) return PhotoScore(bound, utility = false)
    val c = checks()
    val score = qualityScore(lap, expo, c.minEyeOpen)
    // Failed OCR is not evidence a low-scoring picture lacks meaningful text. Skip it without caching.
    check(score >= LOW_QUALITY_SCORE || c.text.succeeded) { "Text analysis unavailable" }
    return PhotoScore(score, isUtility(c.labels, c.text))
}

/** A photo whose Q is at least [bound] is not worst: Q below [LOW_QUALITY_SCORE] is the only worst case. */
internal fun mayBeWorst(bound: Float): Boolean = bound < LOW_QUALITY_SCORE

/**
 * The Worst Shots scan (PRD §2.11, iOS `SwipeSessionViewModel.swift:247-275`). [analyze] scores one photo, or returns
 * null when it cannot be decoded (skipped, not cached). Up to [PARALLEL] photos are scored at once. Scores go to
 * [store] after each chunk, so a cancelled scan resumes and a second open scores only new or changed photos.
 */
// shortcut: the cache is a store file, not ScanRepository, because CleanupTool has no WorstShots entry (CR), move it when the CR lands.
class WorstShotsScanner(private val store: SavedScanStore?, private val analyze: suspend (MediaItem) -> PhotoScore?) {
    /** The worst candidates, Q ascending, then oldest, then key. Only full access uses the disk cache. */
    suspend fun scan(
        candidates: List<MediaItem>,
        full: Boolean,
        isCurrent: () -> Boolean = { true },
        onProgress: (Float) -> Unit,
    ): List<WorstShot> = traceWorstShots("WorstShots.scan") {
        fun checkCurrent() {
            if (!isCurrent()) throw WorstShotsInvalidated()
        }
        checkCurrent()
        if (candidates.isEmpty()) return@traceWorstShots emptyList()
        val cacheStore = store.takeIf { full }
        var writeCache = cacheStore != null
        val cache = traceWorstShots("WorstShots.cacheRead") {
            cacheStore?.load(CACHE, STAMP, CACHE_SERIALIZER)?.value.orEmpty()
        }
        checkCurrent()
        val scored = HashMap<String, CachedScore>()
        val pending = mutableListOf<MediaItem>()
        for (item in candidates) {
            val hit = cache[item.key]?.takeIf { it.fingerprint == fingerprint(item) }
            if (hit != null) scored[item.key] = hit else pending += item
        }
        var done = candidates.size - pending.size
        onProgress(done.toFloat() / candidates.size)
        val gate = Semaphore(PARALLEL)
        suspend fun saveCache() {
            checkCurrent()
            if (!writeCache || cacheStore == null) return
            try {
                traceWorstShots("WorstShots.cacheWrite") {
                    cacheStore.save(CACHE, STAMP, scored, CACHE_SERIALIZER)
                }
            } catch (_: IOException) {
                // A cache is optional; continue scoring and avoid repeated writes to a full disk.
                writeCache = false
            } catch (_: IllegalStateException) {
                // SavedScanStore reports a failed atomic rename with IllegalStateException.
                writeCache = false
            } catch (_: SecurityException) {
                writeCache = false
            }
        }
        for (chunk in pending.chunked(CHECKPOINT_EVERY)) {
            val photos = traceWorstShots("WorstShots.scoreChunk") {
                coroutineScope {
                    chunk.map { item ->
                        async {
                            gate.withPermit {
                                checkCurrent()
                                scoreOrSkip(item)
                            }
                        }
                    }.awaitAll()
                }
            }
            checkCurrent()
            var added = false
            chunk.forEachIndexed { i, item ->
                photos[i]?.let {
                    scored[item.key] = CachedScore(fingerprint(item), it)
                    added = true
                }
            }
            done += chunk.size
            onProgress(done.toFloat() / candidates.size)
            if (added) saveCache()
        }
        // An entirely warm scan can still have removed candidates to prune.
        if (pending.isEmpty() && scored.size < cache.size) saveCache()
        checkCurrent()
        if (scored.isEmpty()) throw WorstShotsUnavailable()
        candidates.mapNotNull { item ->
            val photo = scored[item.key]?.photo ?: return@mapNotNull null
            if (photo.score < LOW_QUALITY_SCORE && !photo.utility) WorstShot(item, photo.score) else null
        }.sortedWith(WorstShot.order)
    }

    /** One photo that cannot be read (a bad file, an ML Kit error) is skipped, not cached. It must not stop the scan. */
    private suspend fun scoreOrSkip(item: MediaItem): PhotoScore? = try {
        analyze(item)
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

    companion object {
        const val CACHE = "worstShots.scores"

        /** One score rule for every saved score. Bump when the Q terms or the stored values change (v3: generation-aware fingerprints). */
        const val STAMP = "v3"

        /** Photos scored at once. */
        const val PARALLEL = 4

        // shortcut: the whole cache is rewritten every 500 photos, so a cancel loses at most 500 scores, move to an append log if a 25,000-photo device run shows the write cost.
        const val CHECKPOINT_EVERY = 500

        private val CACHE_SERIALIZER: KSerializer<Map<String, CachedScore>> =
            MapSerializer(String.serializer(), CachedScore.serializer())

        /** Generation changes even when an edit keeps the same size and timestamp. */
        private fun fingerprint(item: MediaItem) =
            "${item.generationModified}:${item.sizeBytes}:${item.dateModifiedMs}"

        /**
         * The scanner on the app's engine and loader. The label floor is the Smart Categories Balanced floor. The
         * bitmap is decoded at 512 px and recycled after use.
         */
        fun of(store: SavedScanStore?, engine: AnalysisEngine, thumbnails: ThumbnailLoader) = WorstShotsScanner(store) { item ->
            thumbnails.decodeForAnalysis(item, ANALYSIS_EDGE)?.let { bitmap ->
                try {
                    withContext(Dispatchers.Default) {
                        scorePhoto(grayBuffer(bitmap)) {
                            // shortcut: utility labels use the Smart Categories Balanced floor, calibrate the floor on a device.
                            PhotoChecks(
                                labels = engine.labels(bitmap, CategorySensitivity.Balanced.confidenceFloor).keys,
                                text = engine.text(bitmap),
                                minEyeOpen = engine.faces(bitmap).minEyeOpenProbability,
                            )
                        }
                    }
                } finally {
                    bitmap.recycle()
                }
            }
        }
    }
}

/** The library/permission snapshot expired, or no candidate could be analyzed at all. */
internal class WorstShotsInvalidated : Exception()
internal class WorstShotsUnavailable : Exception()

private val worstTraceCookie = AtomicInteger()

/** Opt-in system traces only. No paths, media IDs, scores or decoded content. */
internal suspend fun <T> traceWorstShots(name: String, block: suspend () -> T): T {
    if (!Trace.isEnabled()) return block()
    val cookie = worstTraceCookie.getAndIncrement()
    Trace.beginAsyncSection(name, cookie)
    return try {
        block()
    } finally {
        Trace.endAsyncSection(name, cookie)
    }
}
