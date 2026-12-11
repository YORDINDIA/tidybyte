package com.sakshammittal.tidybyte.core.analysis.motion

import android.content.Context
import com.sakshammittal.tidybyte.core.analysis.api.MotionPhotoInfo
import com.sakshammittal.tidybyte.core.media.api.MediaItem
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/**
 * Writes the embedded video of a Motion Photo to one cache file, for playback. Each play overwrites the file. Nothing is deleted.
 */
class MotionPreviews(
    private val context: Context,
    private val cacheDir: File,
    private val temporary: Boolean = false,
) {
    suspend fun extract(item: MediaItem, info: MotionPhotoInfo): File {
        var path: File? = null
        return try {
            withContext(Dispatchers.IO) {
                val file = if (temporary) File.createTempFile(PREVIEW_PREFIX, ".mp4", cacheDir) else File(cacheDir, "motion_preview.mp4")
                path = file
                context.withMotionBytes(item) { source -> file.outputStream().use { MotionPhotoStrip.writeVideo(source, info, it) } }
                file
            }
        } catch (e: Exception) {
            if (temporary) withContext(NonCancellable) { path?.let { removeTemp(it) } }
            throw e
        }
    }

    /** Can delete only a generated review preview in our own cache; never a MediaStore row. */
    suspend fun removeTemp(file: File): Unit = withContext(Dispatchers.IO) {
        if (!temporary || !file.name.startsWith(PREVIEW_PREFIX) || !file.name.endsWith(".mp4")) return@withContext
        val verified = runCatching { file.canonicalFile.parentFile == cacheDir.canonicalFile }.getOrDefault(false)
        if (verified) File(cacheDir, file.name).delete()
    }

    private companion object {
        const val PREVIEW_PREFIX = "motion-review-preview-"
    }
}
