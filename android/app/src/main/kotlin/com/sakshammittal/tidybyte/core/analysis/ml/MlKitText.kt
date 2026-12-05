package com.sakshammittal.tidybyte.core.analysis.ml

import android.graphics.Bitmap
import android.graphics.Rect
import android.util.Log
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import com.sakshammittal.tidybyte.core.analysis.api.TextAmount
import java.io.Closeable
import kotlin.coroutines.cancellation.CancellationException

/** An element below this confidence does not count (iOS `minimumConfidence`, `VisionAnalysisService.swift:350`). */
internal const val MIN_ELEMENT_CONFIDENCE = 0.5f

/** ML Kit text recognition v2, bundled Latin model (PRD §3.2 Text Photos). The client is created on first use. */
class MlKitText(
    private val newClient: () -> TextRecognizer = { TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS) },
) : Closeable {
    private val client = lazy(newClient)

    /** A failure reads as `succeeded = false`, never as "no text". */
    suspend fun read(bitmap: Bitmap): TextAmount = try {
        val text = client.value.process(InputImage.fromBitmap(bitmap, 0)).await()
        val lines = text.textBlocks.flatMap { it.lines }.map { line ->
            OcrLine(line.boundingBox, line.elements.map { it.text to it.confidence })
        }
        textAmount(lines, bitmap.width, bitmap.height)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(TAG, "Text recognition failed", e)
        TextAmount(characterCount = 0, lineCount = 0, coverage = 0f, succeeded = false)
    }

    override fun close() {
        if (client.isInitialized()) client.value.close()
    }

    private companion object {
        const val TAG = "MlKitText"
    }
}

/** One recognised line: its box, and its elements as (text, confidence). The seam that JVM tests feed. */
internal class OcrLine(val box: Rect?, val elements: List<Pair<String, Float>>)

/**
 * iOS `analyzeText` (`VisionAnalysisService.swift:350-372`), per element: only elements at or above
 * [MIN_ELEMENT_CONFIDENCE] count, and a line counts when it keeps an alphanumeric character. Coverage adds every line
 * box, with no confidence filter, as iOS `classifyImageContent` does (:409-414).
 */
internal fun textAmount(lines: List<OcrLine>, width: Int, height: Int): TextAmount {
    var characters = 0
    var lineCount = 0
    var coverage = 0f
    for (line in lines) {
        line.box?.let { coverage += areaFraction(it, width, height) }
        // `!(c < min)` keeps NaN: an element with no confidence value counts.
        val count = line.elements.filter { (_, confidence) -> !(confidence < MIN_ELEMENT_CONFIDENCE) }
            .sumOf { (text, _) -> text.codePoints().filter(Character::isLetterOrDigit).count().toInt() }
        if (count > 0) {
            characters += count
            lineCount++
        }
    }
    return TextAmount(characterCount = characters, lineCount = lineCount, coverage = coverage.coerceAtMost(1f))
}
