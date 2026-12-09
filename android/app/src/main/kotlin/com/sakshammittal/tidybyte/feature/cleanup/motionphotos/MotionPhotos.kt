package com.sakshammittal.tidybyte.feature.cleanup.motionphotos

import com.sakshammittal.tidybyte.core.media.api.MediaItem
import com.sakshammittal.tidybyte.core.media.api.MediaQueries

object MotionPhotoPolicy {
    /** The name-rule candidates (`.MP.` or `MVIMG_`, JPEG or HEIC) that are not the app's own copies. The parser confirms each one. */
    fun listed(photos: List<MediaItem>, done: Set<String>): List<MediaItem> =
        photos.filter { MediaQueries.isMotionPhoto(it) && it.key !in done }
}
