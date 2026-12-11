package com.sakshammittal.tidybyte.fakes

import com.sakshammittal.tidybyte.core.media.api.MediaItem
import kotlin.random.Random

/**
 * Seeded generators for property tests. Only JUnit is approved, so a property is a loop over [cases] random inputs from
 * a fixed seed: a failure names the seed and case, and the same run reproduces it.
 */
inline fun forAll(cases: Int = 500, seed: Long = 20261211L, check: (Random, Int) -> Unit) {
    val random = Random(seed)
    repeat(cases) { case ->
        try {
            check(random, case)
        } catch (e: AssertionError) {
            throw AssertionError("Property failed on case $case (seed $seed): ${e.message}", e)
        }
    }
}

private val folders = listOf(
    "DCIM/Camera/", "Pictures/Screenshots/", "DCIM/Screenshots/", "Movies/Screen recordings/", "Download/",
    "Pictures/Trip/", "Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Images/", "Pictures/Telegram/",
    "Pictures/Signal/", "Download/Sub/", "Pictures/Downloads/", "DCIM/", "Pictures/",
)
private val mimes = listOf(
    "image/jpeg", "image/png", "image/heic", "image/webp", "image/gif", "image/avif", "image/heif-sequence",
    "video/mp4", "video/quicktime", "video/3gpp",
)
private val names = listOf(
    "IMG_%d.jpg", "PXL_%d.MP.jpg", "MVIMG_%d.jpg", "Screenshot_%d.png", "screen-20261205-08%04d.mp4",
    "RPReplay_Final%d.MP4", "VID_%d.mp4", "anim_%d.gif", "clip_%d.heics", "Screen_Recording_%d.mp4", "doc %d.png",
)

/** A media item with varied folder, type, name, size (0 = unknown), dimensions and favorite flag. */
fun Random.nextMediaItem(id: Long): MediaItem {
    val mime = mimes.random(this)
    val path = folders.random(this)
    return mediaItem(
        id,
        displayName = names.random(this).format(nextInt(0, 10_000)),
        relativePath = path,
        mimeType = mime,
        sizeBytes = if (nextInt(10) == 0) 0 else nextLong(1, 3_000_000_000),
        dateTakenMs = if (nextInt(8) == 0) null else nextLong(0, 1_800_000_000_000),
        isFavorite = nextInt(6) == 0,
    ).copy(
        width = nextInt(0, 8_000),
        height = nextInt(0, 8_000),
        durationMs = if (mime.startsWith("video/")) nextLong(0, 3_600_000) else 0,
        generationModified = nextLong(0, 1_000_000),
    )
}

fun Random.nextMediaItems(max: Int = 40): List<MediaItem> = List(nextInt(0, max + 1)) { nextMediaItem(it + 1L) }
