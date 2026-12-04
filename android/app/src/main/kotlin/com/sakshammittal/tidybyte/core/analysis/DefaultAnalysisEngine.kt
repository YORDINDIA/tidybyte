package com.sakshammittal.tidybyte.core.analysis

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.provider.MediaStore
import android.util.Log
import com.sakshammittal.tidybyte.core.analysis.api.AnalysisEngine
import com.sakshammittal.tidybyte.core.analysis.api.FaceSummary
import com.sakshammittal.tidybyte.core.analysis.api.MotionPhotoInfo
import com.sakshammittal.tidybyte.core.analysis.api.TextAmount
import com.sakshammittal.tidybyte.core.analysis.embed.LiteRtEmbedder
import com.sakshammittal.tidybyte.core.analysis.hash.sha256
import com.sakshammittal.tidybyte.core.media.api.MediaItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The app's [AnalysisEngine]. The embedder loads on first use; when it cannot load, [embedding] is null and callers use dHash. */
class DefaultAnalysisEngine(
    private val context: Context,
    openEmbedder: () -> LiteRtEmbedder = { LiteRtEmbedder.open(context) },
) : AnalysisEngine {
    private val embedder = lazy {
        try {
            openEmbedder()
        } catch (e: Throwable) { // A missing native library is a LinkageError, not an Exception.
            Log.w(TAG, "Embedder unavailable, callers fall back to dHash", e)
            null
        }
    }

    /** Original bytes when `ACCESS_MEDIA_LOCATION` is granted; else the redacted bytes, the same for every item. */
    override suspend fun sha256(item: MediaItem): String? {
        val original = context.checkSelfPermission(Manifest.permission.ACCESS_MEDIA_LOCATION) == PackageManager.PERMISSION_GRANTED
        return sha256(context.contentResolver, if (original) MediaStore.setRequireOriginal(item.uri) else item.uri)
    }

    override suspend fun embedding(bitmap: Bitmap): FloatArray? = withContext(Dispatchers.Default) { embedder.value?.embed(bitmap) }

    // shortcut: no ML Kit yet, recognition reads as failed (not "no text"); AND-11 (Wave 2) adds it.
    override suspend fun text(bitmap: Bitmap) = TextAmount(characterCount = 0, lineCount = 0, coverage = 0f, succeeded = false)

    // shortcut: no ML Kit yet, no labels; AND-11 (Wave 2) adds it.
    override suspend fun labels(bitmap: Bitmap, confidenceFloor: Float): Map<String, Float> = emptyMap()

    // shortcut: no ML Kit yet, no faces (Worst Shots F = 1); AND-11 (Wave 2) adds it.
    override suspend fun faces(bitmap: Bitmap) = FaceSummary(count = 0, largestFaceFraction = 0f, minEyeOpenProbability = null)

    // shortcut: no Motion Photo parsing yet, every item reads as not a motion photo; AND-34 (Wave 5) adds it.
    override suspend fun motionPhoto(item: MediaItem): MotionPhotoInfo? = null

    override fun close() {
        if (embedder.isInitialized()) embedder.value?.close()
    }

    private companion object {
        const val TAG = "AnalysisEngine"
    }
}
