package com.sakshammittal.tidybyte.core.analysis

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import com.sakshammittal.tidybyte.core.analysis.image.ANALYSIS_EDGE
import com.sakshammittal.tidybyte.core.analysis.ml.LabelTaxonomy
import com.sakshammittal.tidybyte.core.media.api.CategorySensitivity
import com.sakshammittal.tidybyte.core.media.api.MediaItem
import com.sakshammittal.tidybyte.core.media.thumbnail.LruThumbnailLoader
import com.sakshammittal.tidybyte.spike.Row
import com.sakshammittal.tidybyte.spike.Spike
import com.sakshammittal.tidybyte.spike.query
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * AND-11 on the `seed.py` sets `text`, `distinct` and `faces`, through the app's own path (`LruThumbnailLoader`,
 * `DefaultAnalysisEngine`). Logs every result to logcat tag SPIKE. Skips on a device without the fixtures.
 */
@RunWith(AndroidJUnit4::class)
class MlKitDeviceTest {
    private val loader = LruThumbnailLoader(Spike.ctx)
    private val engine = DefaultAnalysisEngine(Spike.ctx)

    @After
    fun close() = engine.close()

    @Test
    fun textHeavyOnTheTextSetOnly() = runBlocking {
        Spike.grantMediaRead()
        // Text Photos analyses 1024 px (`TextPhotosViewModel.swift:311`).
        val text = rows("Pictures/TBSeed/Text/").associate { it.name to engine.text(bitmap(it, 1024)) }
        val plain = rows("Pictures/TBSeed/Distinct/").associate { it.name to engine.text(bitmap(it, 1024)) }
        text.forEach { (name, amount) -> Spike.log("AND11 text $name $amount heavy=${amount.isTextHeavy}") }
        plain.forEach { (name, amount) -> Spike.log("AND11 plain $name $amount heavy=${amount.isTextHeavy}") }
        assertTrue("not text-heavy: " + text.filterValues { !it.isTextHeavy }.keys, text.values.all { it.isTextHeavy })
        assertTrue("text-heavy: " + plain.filterValues { it.isTextHeavy }.keys, plain.values.none { it.isTextHeavy })
    }

    @Test
    fun elementConfidencesAreRealValues() = runBlocking {
        Spike.grantMediaRead()
        // The 0.5 filter assumes ML Kit gives a confidence per element. NaN or all 0 means it gives none.
        val document = rows("Pictures/TBSeed/Text/").first { it.name == "IMG_document_0.jpg" }
        val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        try {
            val text = Tasks.await(recognizer.process(InputImage.fromBitmap(bitmap(document, 1024), 0)))
            val confidences = text.textBlocks.flatMap { it.lines }.flatMap { it.elements }.map { it.confidence }.sorted()
            Spike.log(
                "AND11 element confidences n=${confidences.size} min=${confidences.firstOrNull()} " +
                    "median=${confidences.getOrNull(confidences.size / 2)} max=${confidences.lastOrNull()} " +
                    "nan=${confidences.count { it.isNaN() }} zero=${confidences.count { it == 0f }}",
            )
            assertTrue(confidences.isNotEmpty())
            assertTrue("no real confidence values", confidences.any { it > 0f && it <= 1f })
        } finally {
            recognizer.close()
        }
    }

    @Test
    fun aFaceWithAnEyeValue() = runBlocking {
        Spike.grantMediaRead()
        val faces = rows("Pictures/TBSeed/Faces/").map { row -> engine.faces(bitmap(row, ANALYSIS_EDGE)).also { Spike.log("AND11 faces ${row.name} $it") } }
        assertTrue(faces.any { it.count > 0 && it.minEyeOpenProbability != null && it.largestFaceFraction > 0f })
    }

    @Test
    fun labelsAtTheBroadFloor() = runBlocking {
        Spike.grantMediaRead()
        val floor = CategorySensitivity.Broad.confidenceFloor
        val labels = rows("Pictures/TBSeed/Distinct/").filter { "landscape" in it.name }.map { row ->
            engine.labels(bitmap(row, ANALYSIS_EDGE), floor).also { found ->
                Spike.log("AND11 labels ${row.name} $found buckets=${found.keys.mapNotNull(LabelTaxonomy::category).toSet()}")
            }
        }
        assertTrue(labels.any { it.isNotEmpty() })
        assertTrue(labels.flatMap { it.values }.all { it >= floor })
    }

    private fun rows(path: String): List<Row> = query(Spike.images, "relative_path=?", arrayOf(path)).also {
        assumeTrue("seed.py set missing: $path", it.isNotEmpty())
    }

    private suspend fun bitmap(row: Row, edge: Int) =
        checkNotNull(loader.decodeForAnalysis(item(row), edge)) { "decode failed: ${row.name}" }

    private fun item(row: Row) = MediaItem(
        id = row.id, volume = "external", displayName = row.name, relativePath = row.path, bucketId = 0, bucketName = "",
        mimeType = "image/jpeg", sizeBytes = 0, dateTakenMs = null, dateModifiedMs = 0, width = 0, height = 0,
        orientation = 0, durationMs = 0, isFavorite = false, generationModified = 0,
    )
}
