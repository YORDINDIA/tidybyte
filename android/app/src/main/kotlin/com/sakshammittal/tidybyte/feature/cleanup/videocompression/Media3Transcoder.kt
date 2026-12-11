package com.sakshammittal.tidybyte.feature.cleanup.videocompression

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.Presentation
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import androidx.media3.transformer.VideoEncoderSettings
import com.sakshammittal.tidybyte.core.media.api.MediaItem
import com.sakshammittal.tidybyte.core.work.compression.EncodeResult
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import androidx.media3.common.MediaItem as Media3Item

/**
 * The video encoder on the device (D5): Media3 Transformer to MP4 in [videoMimeType], with encoder fallback on and the
 * audio passed through. A requested bitrate makes Transformer re-encode, so a same-codec source is never only
 * re-muxed. One export at a time; build, poll and cancel all run on the main thread, which Transformer needs.
 */
@OptIn(UnstableApi::class)
class Media3Transcoder(private val context: Context, private val encoderTypes: (width: Int, height: Int) -> Set<String>) : VideoTranscoder {
    /**
     * The share of the running export that is done; null between exports. Process-wide: a screen opened again
     * builds a new transcoder, while the batch still runs on the old one.
     */
    val fraction: StateFlow<Float?> get() = progress

    override suspend fun transcode(original: MediaItem, target: VideoTarget, out: File): EncodeResult = withContext(Dispatchers.Main) {
        val result = CompletableDeferred<ExportResult>()
        val transformer = Transformer.Builder(context)
            .setVideoMimeType(videoMimeType(encoderTypes(original.width, original.height)))
            .setEncoderFactory(
                DefaultEncoderFactory.Builder(context)
                    .setEnableFallback(true)
                    .setRequestedVideoEncoderSettings(VideoEncoderSettings.Builder().setBitrate(target.bitrate).build())
                    .build(),
            )
            .addListener(object : Transformer.Listener {
                override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                    result.complete(exportResult)
                }

                override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
                    result.completeExceptionally(exportException)
                }
            })
            .build()
        val effects = target.shortSide?.let { Effects(emptyList(), listOf(Presentation.createForShortSide(it))) } ?: Effects.EMPTY
        transformer.start(EditedMediaItem.Builder(Media3Item.fromUri(original.uri)).setEffects(effects).build(), out.path)
        val holder = ProgressHolder()
        try {
            while (withTimeoutOrNull(POLL_MS) { result.await() } == null) {
                if (transformer.getProgress(holder) == Transformer.PROGRESS_STATE_AVAILABLE) done.value = holder.progress / 100f
            }
            EncodeResult(MimeTypes.VIDEO_MP4)
        } finally {
            // A stop cancels this coroutine (COMP-08): the export ends here, on the main thread.
            if (!result.isCompleted) transformer.cancel()
            done.value = null
        }
    }

    private companion object {
        const val POLL_MS = 500L

        /** One export at a time, so one share for every instance. */
        val done = MutableStateFlow<Float?>(null)
        val progress: StateFlow<Float?> = done.asStateFlow()
    }
}
