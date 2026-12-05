package com.sakshammittal.tidybyte.feature.cleanup.motionphotos

import android.content.Context
import com.sakshammittal.tidybyte.core.analysis.api.MotionPhotoInfo
import com.sakshammittal.tidybyte.core.analysis.motion.MotionPhotoStrip
import com.sakshammittal.tidybyte.core.analysis.motion.withMotionBytes
import com.sakshammittal.tidybyte.core.media.api.MediaItem
import com.sakshammittal.tidybyte.core.media.api.MediaQueries
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

object MotionPhotoPolicy {
    /** The name-rule candidates (`.MP.` or `MVIMG_`, JPEG or HEIC) that are not the app's own copies. The parser confirms each one. */
    fun listed(photos: List<MediaItem>, done: Set<String>): List<MediaItem> =
        photos.filter { MediaQueries.isMotionPhoto(it) && it.key !in done }
}

/**
 * Writes the embedded video of a Motion Photo to one cache file, for playback. Each play overwrites the file. Nothing is deleted.
 */
class MotionPreviews(private val context: Context, private val cacheDir: File) {
    suspend fun extract(item: MediaItem, info: MotionPhotoInfo): File = withContext(Dispatchers.IO) {
        val file = File(cacheDir, PREVIEW_NAME)
        context.withMotionBytes(item) { source -> file.outputStream().use { MotionPhotoStrip.writeVideo(source, info, it) } }
        file
    }

    private companion object {
        const val PREVIEW_NAME = "motion_preview.mp4"
    }
}
