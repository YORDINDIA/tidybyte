package com.sakshammittal.tidybyte.core.media.thumbnail

import android.app.ActivityManager
import android.content.ComponentCallbacks2
import android.content.ContentResolver
import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.CancellationSignal
import android.util.LruCache
import android.util.Size
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import com.sakshammittal.tidybyte.core.media.api.MediaItem
import com.sakshammittal.tidybyte.core.media.api.ThumbnailLoader
import kotlin.coroutines.resume
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

/** The system thumbnail call (`ContentResolver.loadThumbnail`). Throws on a failure or a cancel. */
internal fun interface ThumbnailSource {
    fun load(uri: Uri, size: Size, signal: CancellationSignal): Bitmap
}

/**
 * Thumbnails from `ContentResolver.loadThumbnail`, cached in an LRU of 1/8 of the memory class. The key holds
 * `generationModified`, so an edited item never shows a stale thumbnail; deleted items age out. Failures are not
 * cached. A cancelled load cancels its `CancellationSignal`, so MediaProvider stops the work.
 */
class LruThumbnailLoader internal constructor(
    private val resolver: ContentResolver,
    maxBytes: Int,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val source: ThumbnailSource = ThumbnailSource(resolver::loadThumbnail),
) : ThumbnailLoader {

    constructor(context: Context) : this(
        context.contentResolver,
        context.getSystemService(ActivityManager::class.java).memoryClass * 1024 * 1024 / 8,
    )

    private val cache = object : LruCache<String, ImageBitmap>(maxBytes) {
        override fun sizeOf(key: String, value: ImageBitmap) = value.asAndroidBitmap().allocationByteCount
    }

    override suspend fun load(item: MediaItem, sizePx: Int): ImageBitmap? {
        val bucket = bucket(sizePx)
        val cacheKey = "${item.key}|${item.generationModified}|$bucket"
        cache.get(cacheKey)?.let { return it }
        val bitmap = suspendCancellableCoroutine<Bitmap?> { continuation ->
            val signal = CancellationSignal()
            continuation.invokeOnCancellation { signal.cancel() }
            io.asExecutor().execute {
                // Any failure is null, and the continuation always resumes: an exception here would kill the IO
                // thread and leave the caller suspended. A cancel throws IOException or OperationCanceledException.
                val result = try {
                    source.load(item.uri, Size(bucket, bucket), signal)
                } catch (_: Exception) {
                    null
                }
                // Ignored when the coroutine was cancelled.
                continuation.resume(result)
            }
        } ?: return null
        return bitmap.asImageBitmap().also { cache.put(cacheKey, it) }
    }

    /** Photos only: `ImageDecoder` reads no video frames, so a video gives null. */
    override suspend fun decodeForAnalysis(item: MediaItem, maxEdgePx: Int): Bitmap? = withContext(io) {
        if (item.isVideo) return@withContext null
        try {
            val bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, item.uri)) { decoder, info, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                val longest = maxOf(info.size.width, info.size.height)
                if (longest > maxEdgePx) {
                    val scale = maxEdgePx.toDouble() / longest
                    decoder.setTargetSize(
                        maxOf(1, (info.size.width * scale).roundToInt()),
                        maxOf(1, (info.size.height * scale).roundToInt()),
                    )
                }
            }
            // A 16-bit HDR source decodes as RGBA_F16; analysis reads ARGB_8888.
            if (bitmap.config == Bitmap.Config.ARGB_8888) bitmap else bitmap.copy(Bitmap.Config.ARGB_8888, false)
        } catch (_: Exception) {
            // No suspension point in this block, so no CancellationException to rethrow.
            null
        }
    }

    override fun evict(keys: Collection<String>) {
        val gone = keys.toHashSet()
        cache.snapshot().keys.filter { it.substringBefore('|') in gone }.forEach(cache::remove)
    }

    override fun clear() = cache.evictAll()

    /** The app calls this from `onTrimMemory`: in the background drop everything, when the UI hides keep half. */
    fun onTrimMemory(level: Int) {
        when {
            level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND -> clear()
            level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN -> cache.trimToSize(cache.maxSize() / 2)
        }
    }

    private companion object {
        /** Requests round up to a multiple of this, so near sizes share one entry. */
        const val BUCKET_PX = 128

        fun bucket(sizePx: Int) = maxOf(BUCKET_PX, (sizePx + BUCKET_PX - 1) / BUCKET_PX * BUCKET_PX)
    }
}
