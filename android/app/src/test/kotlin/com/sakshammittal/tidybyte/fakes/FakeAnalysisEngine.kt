package com.sakshammittal.tidybyte.fakes

import android.graphics.Bitmap
import com.sakshammittal.tidybyte.core.analysis.api.AnalysisEngine
import com.sakshammittal.tidybyte.core.analysis.api.FaceSummary
import com.sakshammittal.tidybyte.core.analysis.api.MotionPhotoInfo
import com.sakshammittal.tidybyte.core.analysis.api.TextAmount
import com.sakshammittal.tidybyte.core.media.api.MediaItem

/** Answers from the maps and lambdas a test sets. Defaults: no hash, no embedding, no text, no labels, no face. */
class FakeAnalysisEngine : AnalysisEngine {
    val hashes = mutableMapOf<String, String>()
    val motionPhotos = mutableMapOf<String, MotionPhotoInfo>()
    var embeddingOf: (Bitmap) -> FloatArray? = { null }
    var textAmount: (Bitmap) -> TextAmount = { TextAmount(0, 0, 0f) }
    var labelMap: (Bitmap) -> Map<String, Float> = { emptyMap() }
    var faceSummary: (Bitmap) -> FaceSummary = { FaceSummary(0, 0f, null) }
    var closed = false
        private set

    override suspend fun sha256(item: MediaItem) = hashes[item.key]

    override suspend fun embedding(bitmap: Bitmap) = embeddingOf(bitmap)

    override suspend fun text(bitmap: Bitmap) = textAmount(bitmap)

    override suspend fun labels(bitmap: Bitmap, confidenceFloor: Float) = labelMap(bitmap).filterValues { it >= confidenceFloor }

    override suspend fun faces(bitmap: Bitmap) = faceSummary(bitmap)

    override suspend fun motionPhoto(item: MediaItem) = motionPhotos[item.key]

    override fun close() {
        closed = true
    }
}
