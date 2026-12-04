package com.sakshammittal.tidybyte.core.analysis.api

import android.graphics.Bitmap
import com.sakshammittal.tidybyte.core.media.api.MediaItem

/** On-device analysis that needs a model or file I/O. Pure image math is in `core.analysis.image`. */
interface AnalysisEngine {
    /** SHA-256 of the original bytes (`MediaStore.setRequireOriginal`), lowercase hex. Null = unreadable. */
    suspend fun sha256(item: MediaItem): String?

    /** An L2-normalised image embedding from LiteRT. Null = no model or a failed run. PENDING SP8 (artifact, threshold). */
    suspend fun embedding(bitmap: Bitmap): FloatArray?

    /** ML Kit text recognition, bundled Latin model. */
    suspend fun text(bitmap: Bitmap): TextAmount

    /** ML Kit image labels at or above [confidenceFloor], label to confidence. */
    suspend fun labels(bitmap: Bitmap, confidenceFloor: Float): Map<String, Float>

    /** ML Kit face detection, with eye classification. */
    suspend fun faces(bitmap: Bitmap): FaceSummary

    /** Motion Photo metadata (XMP `MotionPhoto`/`MicroVideo`). Null = not a motion photo. PENDING SP11. */
    suspend fun motionPhoto(item: MediaItem): MotionPhotoInfo?

    fun close()
}

/**
 * Recognised text. [characterCount] counts alphanumeric characters. [coverage] = text-box area / image area.
 * `succeeded = false` = recognition failed, which is not "no text".
 */
data class TextAmount(
    val characterCount: Int,
    val lineCount: Int,
    val coverage: Float,
    val succeeded: Boolean = true,
) {
    /** iOS `TextPhotosViewModel.swift:38`: 80+ characters, or 4+ lines and 40+ characters. */
    val isTextHeavy: Boolean get() = succeeded && (characterCount >= 80 || (lineCount >= 4 && characterCount >= 40))
}

/** Faces in one image. [minEyeOpenProbability] is null when there is no face or no eye value (Worst Shots F = 1). */
data class FaceSummary(val count: Int, val largestFaceFraction: Float, val minEyeOpenProbability: Float?)

/** Where the embedded video sits in a Motion Photo file, counted from the end. */
data class MotionPhotoInfo(val videoOffsetFromEnd: Long, val videoLength: Long, val presentationTimestampUs: Long?)
