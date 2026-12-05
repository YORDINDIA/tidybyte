package com.sakshammittal.tidybyte.core.analysis.ml

import android.graphics.Bitmap
import android.graphics.Rect
import android.util.Log
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetector
import com.google.mlkit.vision.face.FaceDetectorOptions
import com.sakshammittal.tidybyte.core.analysis.api.FaceSummary
import java.io.Closeable
import kotlin.coroutines.cancellation.CancellationException

/** ML Kit face detection with eye classification (PRD §2.11 F, §3.2 Selfies). The client is created on first use. */
class MlKitFaces(
    private val newClient: () -> FaceDetector = {
        // The options that SP7b ran on the seeded faces.
        FaceDetection.getClient(
            FaceDetectorOptions.Builder()
                .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_ACCURATE)
                .setClassificationMode(FaceDetectorOptions.CLASSIFICATION_MODE_ALL)
                .build(),
        )
    },
) : Closeable {
    private val client = lazy(newClient)

    /** A failure reads as no face, so Worst Shots uses F = 1 and the selfie rule does not match. */
    suspend fun faces(bitmap: Bitmap): FaceSummary = try {
        val faces = client.value.process(InputImage.fromBitmap(bitmap, 0)).await()
        faceSummary(faces.map { FaceBox(it.boundingBox, it.leftEyeOpenProbability, it.rightEyeOpenProbability) }, bitmap.width, bitmap.height)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(TAG, "Face detection failed", e)
        faceSummary(emptyList(), bitmap.width, bitmap.height)
    }

    override fun close() {
        if (client.isInitialized()) client.value.close()
    }

    private companion object {
        const val TAG = "MlKitFaces"
    }
}

/** One detected face. The seam that JVM tests feed. */
internal class FaceBox(val box: Rect, val leftEyeOpen: Float?, val rightEyeOpen: Float?)

/** Largest face area as iOS `faceCoverage` (`VisionAnalysisService.swift:416-421`); the lowest eye value over all faces. */
internal fun faceSummary(faces: List<FaceBox>, width: Int, height: Int) = FaceSummary(
    count = faces.size,
    largestFaceFraction = faces.maxOfOrNull { areaFraction(it.box, width, height) } ?: 0f,
    minEyeOpenProbability = faces.flatMap { listOfNotNull(it.leftEyeOpen, it.rightEyeOpen) }.minOrNull(),
)
