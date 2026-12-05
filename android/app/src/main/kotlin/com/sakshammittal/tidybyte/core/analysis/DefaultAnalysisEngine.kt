package com.sakshammittal.tidybyte.core.analysis

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.provider.MediaStore
import android.util.Log
import com.sakshammittal.tidybyte.core.analysis.api.AnalysisEngine
import com.sakshammittal.tidybyte.core.analysis.api.MotionPhotoInfo
import com.sakshammittal.tidybyte.core.analysis.embed.LiteRtEmbedder
import com.sakshammittal.tidybyte.core.analysis.hash.sha256
import com.sakshammittal.tidybyte.core.analysis.ml.MlKitFaces
import com.sakshammittal.tidybyte.core.analysis.ml.MlKitLabels
import com.sakshammittal.tidybyte.core.analysis.ml.MlKitText
import com.sakshammittal.tidybyte.core.analysis.motion.FileChannelSource
import com.sakshammittal.tidybyte.core.analysis.motion.MotionPhotoParser
import com.sakshammittal.tidybyte.core.media.api.MediaItem
import java.io.FileInputStream
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The app's [AnalysisEngine]. The embedder and the ML Kit clients load on first use. When the embedder cannot load,
 * [embedding] is null and callers use dHash.
 */
class DefaultAnalysisEngine(
    private val context: Context,
    private val mlText: MlKitText = MlKitText(),
    private val mlLabels: MlKitLabels = MlKitLabels(),
    private val mlFaces: MlKitFaces = MlKitFaces(),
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

    override suspend fun text(bitmap: Bitmap) = mlText.read(bitmap)

    override suspend fun labels(bitmap: Bitmap, confidenceFloor: Float) = mlLabels.labels(bitmap, confidenceFloor)

    override suspend fun faces(bitmap: Bitmap) = mlFaces.faces(bitmap)

    // shortcut: HEIC Motion Photos read as not a motion photo, JPEG only; add the HEIC box walk when QA finds one.
    override suspend fun motionPhoto(item: MediaItem): MotionPhotoInfo? {
        if (item.mimeType.lowercase() != "image/jpeg") return null
        val original = context.checkSelfPermission(Manifest.permission.ACCESS_MEDIA_LOCATION) == PackageManager.PERMISSION_GRANTED
        val uri = if (original) MediaStore.setRequireOriginal(item.uri) else item.uri
        return withContext(Dispatchers.IO) {
            try {
                context.contentResolver.openFileDescriptor(uri, "r")?.use { pfd ->
                    MotionPhotoParser.parse(FileChannelSource(FileInputStream(pfd.fileDescriptor).channel))
                }
            } catch (_: IOException) {
                null
            } catch (_: SecurityException) {
                null
            }
        }
    }

    override fun close() {
        if (embedder.isInitialized()) embedder.value?.close()
        mlText.close()
        mlLabels.close()
        mlFaces.close()
    }

    private companion object {
        const val TAG = "AnalysisEngine"
    }
}
