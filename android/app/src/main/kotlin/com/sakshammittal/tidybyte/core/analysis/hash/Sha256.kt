package com.sakshammittal.tidybyte.core.analysis.hash

import android.content.ContentResolver
import android.net.Uri
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

private const val BUFFER_BYTES = 64 * 1024

/** Lowercase hex SHA-256 of [input], read in 64 KB chunks (PRD §3.1). Checks for cancellation before each read. */
suspend fun sha256(input: InputStream): String {
    val digest = MessageDigest.getInstance("SHA-256")
    val buffer = ByteArray(BUFFER_BYTES)
    while (true) {
        currentCoroutineContext().ensureActive()
        val read = input.read(buffer)
        if (read < 0) break
        digest.update(buffer, 0, read)
    }
    return digest.digest().joinToString("") { "%02x".format(it) }
}

/**
 * SHA-256 of the bytes behind [uri], read on [io]. Null when the file cannot be opened or read. A
 * `MediaStore.setRequireOriginal` URI without `ACCESS_MEDIA_LOCATION` throws `UnsupportedOperationException`: also null.
 */
suspend fun sha256(resolver: ContentResolver, uri: Uri, io: CoroutineDispatcher = Dispatchers.IO): String? =
    withContext(io) {
        try {
            resolver.openInputStream(uri)?.use { sha256(it) }
        } catch (_: IOException) {
            null
        } catch (_: SecurityException) {
            null
        } catch (_: UnsupportedOperationException) {
            null
        }
    }
