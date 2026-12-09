package com.sakshammittal.tidybyte.feature.cleanup.videocompression

import androidx.annotation.StringRes
import com.sakshammittal.tidybyte.R
import com.sakshammittal.tidybyte.core.data.db.CompressionMediaType
import com.sakshammittal.tidybyte.core.media.api.MediaItem
import com.sakshammittal.tidybyte.core.work.compression.EncodeResult
import com.sakshammittal.tidybyte.core.work.compression.Encoder
import com.sakshammittal.tidybyte.feature.cleanup.common.ItemSort
import java.io.File
import kotlin.math.max
import kotlin.math.min

/** A video preset (iOS `CompressionPreset`, PRD §3.3), largest first. [id] is the stored `defaultCompressionPreset`. */
enum class VideoPreset(
    val id: String,
    @param:StringRes val label: Int,
    @param:StringRes val description: Int,
    val longEdge: Int,
    val bitrate: Int,
) {
    Hd1080("1080p", R.string.cleanup_preset_1080p, R.string.good_quality_moderate_savings, 1920, 8_000_000),
    Hd720("720p", R.string.cleanup_preset_720p, R.string.decent_quality_major_savings, 1280, 4_000_000),
    Sd480("480p", R.string.cleanup_preset_480p, R.string.lower_quality_maximum_savings, 640, 2_000_000);

    companion object {
        fun of(id: String?): VideoPreset = entries.firstOrNull { it.id == id } ?: Hd1080
    }
}

/** One export (COMP-10): [shortSide] null keeps the size; [bitrate] in bits per second. */
data class VideoTarget(val preset: VideoPreset, val shortSide: Int?, val bitrate: Int)

/** The video list and export rules (iOS `VideoCompressionService`, PRD §3.3). */
object VideoCompressionPolicy {
    val sorts = listOf(ItemSort.Largest, ItemSort.Newest, ItemSort.Oldest, ItemSort.Longest)

    /** Every video that is not one of the app's copies or an original of COMP-16 ([done]). */
    fun listed(videos: List<MediaItem>, done: Set<String>): List<MediaItem> = videos.filter { it.isVideo && it.key !in done }

    /**
     * iOS `effectivePreset`: from [selected] down, the first preset whose long edge the source reaches, so the
     * export never scales up. A source under every preset, or of unknown size, gets the smallest.
     */
    fun effectivePreset(item: MediaItem, selected: VideoPreset): VideoPreset {
        val long = max(item.width, item.height)
        return VideoPreset.entries.drop(selected.ordinal).firstOrNull { long >= it.longEdge } ?: VideoPreset.entries.last()
    }

    /** The source's average bitrate in bits per second, or null when its size or length is unknown. */
    fun sourceBitrate(item: MediaItem): Long? =
        if (item.sizeBytes > 0 && item.durationMs > 0) item.sizeBytes * 8_000 / item.durationMs else null

    /** COMP-10: the size of [effectivePreset] only when the source is larger, and never more bits than the source. */
    fun target(item: MediaItem, selected: VideoPreset): VideoTarget {
        val preset = effectivePreset(item, selected)
        val long = max(item.width, item.height)
        val short = min(item.width, item.height)
        // Even: H.264 and HEVC encoders take even sizes only.
        val shortSide = if (long > preset.longEdge && short > 0) max(2, (short.toLong() * preset.longEdge / long).toInt() / 2 * 2) else null
        val bitrate = min(preset.bitrate.toLong(), sourceBitrate(item) ?: Long.MAX_VALUE).toInt()
        return VideoTarget(preset, shortSide, bitrate)
    }

    /** iOS `estimateSize` on the export's own, capped bitrate: the bitrate / 8 x the length in seconds (at least 1). */
    fun estimate(item: MediaItem, selected: VideoPreset): Long = target(item, selected).bitrate / 8L * max(1L, item.durationMs / 1000)

    /**
     * The row promises a saving only when the export's bitrate is under the source's and the estimate is under the size.
     * Whole seconds can put a capped estimate a few bytes under the size, so the bitrate test comes first.
     */
    fun showsEstimate(item: MediaItem, selected: VideoPreset): Boolean {
        val source = sourceBitrate(item) ?: return false
        return target(item, selected).bitrate < source && estimate(item, selected) < item.sizeBytes
    }
}

/** D5: HEVC when the device has an HEVC encoder ([encoderTypes] lower case), else H.264. The file is always MP4. */
fun videoMimeType(encoderTypes: Set<String>): String = if (HEVC in encoderTypes) HEVC else AVC

private const val HEVC = "video/hevc"
private const val AVC = "video/avc"

/** Exports one video. The real one is [Media3Transcoder]; tests use a fake. */
fun interface VideoTranscoder {
    /** Writes [original] at [target] to [out] as MP4, or returns null when there is nothing to save. */
    suspend fun transcode(original: MediaItem, target: VideoTarget, out: File): EncodeResult?
}

/** One video batch for `CompressionRunner`: each row with its preset. The journal stores the preset after the fallback. */
class VideoBatchEncoder(private val presets: Map<String, VideoPreset>, private val transcoder: VideoTranscoder) : Encoder {
    override val mediaType = CompressionMediaType.Video

    override fun preset(item: MediaItem) = VideoCompressionPolicy.effectivePreset(item, presets.getValue(item.key)).id

    override suspend fun encode(original: MediaItem, out: File): EncodeResult? =
        transcoder.transcode(original, VideoCompressionPolicy.target(original, presets.getValue(original.key)), out)
}
