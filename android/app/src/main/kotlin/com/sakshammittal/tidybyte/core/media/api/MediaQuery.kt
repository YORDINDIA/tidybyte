package com.sakshammittal.tidybyte.core.media.api

/** A detection rule of PRD §1.3 that a query can require or exclude. */
enum class MediaRule { Screenshot, ScreenRecording }

/**
 * A library query. Filters AND together; a set filter matches when any of its values matches.
 * Folder and path matches ignore case. The repository may pre-filter in SQL, but it must return
 * exactly the items that [matches] accepts, sorted by [sort].
 */
data class MediaQuery(
    val kind: MediaKind = MediaKind.Any,
    /** Upper bound on [MediaItem.dateMs], inclusive. */
    val takenAtOrBeforeMs: Long? = null,
    /** Lower bound on [MediaItem.sizeBytes], inclusive. Unknown sizes (0) never match a bound above 0. */
    val minSizeBytes: Long? = null,
    /** `RELATIVE_PATH` equals one of these. */
    val folders: Set<String> = emptySet(),
    /** `RELATIVE_PATH` starts with one of these. */
    val pathPrefixes: Set<String> = emptySet(),
    val require: MediaRule? = null,
    val exclude: Set<MediaRule> = emptySet(),
    val excludeFavorites: Boolean = false,
    val sort: MediaSort = MediaSort.NewestFirst,
) {
    fun matches(item: MediaItem): Boolean =
        when (kind) {
            MediaKind.Any -> true
            MediaKind.Image -> !item.isVideo
            MediaKind.Video -> item.isVideo
        } &&
            (takenAtOrBeforeMs == null || item.dateMs <= takenAtOrBeforeMs) &&
            (minSizeBytes == null || item.sizeBytes >= minSizeBytes) &&
            (folders.isEmpty() || folders.any { it.equals(item.relativePath, ignoreCase = true) }) &&
            (pathPrefixes.isEmpty() || pathPrefixes.any { item.relativePath.startsWith(it, ignoreCase = true) }) &&
            (require == null || MediaQueries.matches(require, item)) &&
            exclude.none { MediaQueries.matches(it, item) } &&
            !(excludeFavorites && item.isFavorite)
}

/** The only home of the PRD §1.3 detection rules and the tool queries. Calibrate on devices. */
object MediaQueries {
    /** "Not in Any Album": the file is in one of these default folders. */
    val defaultFolders: Set<String> = setOf(
        "DCIM/", "DCIM/Camera/", "DCIM/Screenshots/", "Pictures/", "Pictures/Screenshots/", "Movies/", "Download/",
    )

    val all = MediaQuery()
    val photos = MediaQuery(kind = MediaKind.Image)
    val videos = MediaQuery(kind = MediaKind.Video)
    val screenshots = MediaQuery(kind = MediaKind.Image, require = MediaRule.Screenshot)
    val screenRecordings = MediaQuery(kind = MediaKind.Video, require = MediaRule.ScreenRecording)
    val unfiled = MediaQuery(folders = defaultFolders)

    fun largeFiles(minBytes: Long) = MediaQuery(minSizeBytes = minBytes, sort = MediaSort.LargestFirst)

    /** Photos taken on or before [cutoffMs], not favorites, not screenshots (iOS `fetchTextPhotoCandidates`). */
    fun textPhotoCandidates(cutoffMs: Long) = MediaQuery(
        kind = MediaKind.Image,
        takenAtOrBeforeMs = cutoffMs,
        exclude = setOf(MediaRule.Screenshot),
        excludeFavorites = true,
    )

    /** [folders] are `chatAlbumIDs` values (`RELATIVE_PATH`); subfolders such as `Sent/` match too. */
    fun chatMedia(folders: Set<String>) = MediaQuery(pathPrefixes = folders)

    fun album(relativePath: String) = MediaQuery(folders = setOf(relativePath))

    fun matches(rule: MediaRule, item: MediaItem): Boolean = when (rule) {
        MediaRule.Screenshot -> isScreenshot(item)
        MediaRule.ScreenRecording -> isScreenRecording(item)
    }

    /** An image in a `Screenshots/` folder, or named `Screenshot_*`. */
    fun isScreenshot(item: MediaItem): Boolean = !item.isVideo &&
        (item.relativePath.contains("Screenshots/", ignoreCase = true) ||
            item.displayName.startsWith("Screenshot_", ignoreCase = true))

    /** A video named like iOS `RPREPLAY_FINAL*.MP4`, or whose path or name matches `screen[ _-]?record`. */
    fun isScreenRecording(item: MediaItem): Boolean {
        if (!item.isVideo) return false
        val name = item.displayName.uppercase()
        return (name.startsWith("RPREPLAY_FINAL") && name.endsWith(".MP4")) ||
            screenRecord.containsMatchIn(item.relativePath) ||
            screenRecord.containsMatchIn(item.displayName)
    }

    fun isUnfiled(item: MediaItem): Boolean = defaultFolders.any { it.equals(item.relativePath, ignoreCase = true) }

    private val screenRecord = Regex("screen[ _-]?record", RegexOption.IGNORE_CASE)
}
