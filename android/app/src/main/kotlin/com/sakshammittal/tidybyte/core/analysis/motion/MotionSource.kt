package com.sakshammittal.tidybyte.core.analysis.motion

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.MediaStore
import com.sakshammittal.tidybyte.core.media.api.MediaItem
import java.io.FileInputStream
import java.io.IOException

/** The original bytes of [item] when `ACCESS_MEDIA_LOCATION` is granted, else the redacted bytes (as `DefaultAnalysisEngine.sha256`). */
fun Context.motionBytesUri(item: MediaItem): Uri {
    val original = checkSelfPermission(Manifest.permission.ACCESS_MEDIA_LOCATION) == PackageManager.PERMISSION_GRANTED
    return if (original) MediaStore.setRequireOriginal(item.uri) else item.uri
}

/**
 * Runs [block] on the bytes of [item]. Throws [IOException] when the file cannot be opened. The file closes when [block]
 * returns or throws.
 */
fun <T> Context.withMotionBytes(item: MediaItem, block: (ByteSource) -> T): T {
    val pfd = contentResolver.openFileDescriptor(motionBytesUri(item), "r") ?: throw IOException("No file for ${item.uri}")
    return pfd.use { block(FileChannelSource(FileInputStream(it.fileDescriptor).channel)) }
}
