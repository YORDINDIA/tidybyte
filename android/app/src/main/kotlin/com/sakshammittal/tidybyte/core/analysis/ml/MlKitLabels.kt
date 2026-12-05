package com.sakshammittal.tidybyte.core.analysis.ml

import android.graphics.Bitmap
import android.util.Log
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.label.ImageLabeler
import com.google.mlkit.vision.label.ImageLabeling
import com.google.mlkit.vision.label.defaults.ImageLabelerOptions
import java.io.Closeable
import kotlin.coroutines.cancellation.CancellationException

/** ML Kit image labeling, base model (PRD §3.2 Smart Categories). The client is created on first use. */
class MlKitLabels(
    private val newClient: () -> ImageLabeler = {
        // Threshold 0 (the builder accepts 0 to 1): one client serves every floor, and each call applies its own.
        ImageLabeling.getClient(ImageLabelerOptions.Builder().setConfidenceThreshold(0f).build())
    },
) : Closeable {
    private val client = lazy(newClient)

    /**
     * ML Kit label text to confidence, for labels at or above [confidenceFloor]. A failure reads as no labels.
     * shortcut: the `AnalysisEngine` contract has no failure flag, so Smart Categories files a failed photo as Other; add
     * a flag with AND-31 if that shows in QA.
     */
    suspend fun labels(bitmap: Bitmap, confidenceFloor: Float): Map<String, Float> = try {
        client.value.process(InputImage.fromBitmap(bitmap, 0)).await()
            .filter { it.confidence >= confidenceFloor }
            .associate { it.text to it.confidence }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(TAG, "Image labeling failed", e)
        emptyMap()
    }

    override fun close() {
        if (client.isInitialized()) client.value.close()
    }

    private companion object {
        const val TAG = "MlKitLabels"
    }
}
