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

    /** The chat buckets of PRD §3.2, used while `chatAlbumIDs` is unset. */
    val DEFAULT_CHAT_BUCKETS = listOf(
        "WhatsApp Images", "WhatsApp Video", "WhatsApp Animated Gifs",
        "WhatsApp Business Images", "WhatsApp Business Video",
        "Telegram Images", "Telegram Video",
        "Signal", "Messenger", "LINE", "WeiXin", "WeChat",
        "Viber Images", "Viber Videos",
        // Last, so `firstOrNull` picks a specific bucket first: `.../WhatsApp/Media/WhatsApp Images/` is "WhatsApp Images".
        "WhatsApp", "Telegram",
    )

    /**
     * The entry of [entries] that holds a file in [relativePath] (bucket [bucketName]), or null; the first match wins. An
     * entry with a `/` is a `RELATIVE_PATH` (a `chatAlbumIDs` value, such as `Download/`): the folder and its subfolders.
     * Any other entry is a bucket name: `BUCKET_DISPLAY_NAME`, or a whole folder name anywhere in the path, so
     * `.../WhatsApp Images/Sent/` is in "WhatsApp Images", "LINE" is not in `Pictures/Online/`, and "WhatsApp Video" is
     * not in "WhatsApp Business Video". Case is ignored.
     */
    fun chatBucket(relativePath: String, bucketName: String, entries: Collection<String>): String? = entries.firstOrNull { entry ->
        val name = entry.trim('/')
        when {
            name.isEmpty() -> false
            '/' in entry -> relativePath.startsWith("$name/", ignoreCase = true)
            else -> bucketName.equals(name, ignoreCase = true) || "/$relativePath".contains("/$name/", ignoreCase = true)
        }
    }

    fun chatBucket(item: MediaItem, entries: Collection<String>): String? = chatBucket(item.relativePath, item.bucketName, entries)

    /** The name a bucket entry shows: the entry, or the last folder of a path. */
    fun chatBucketName(entry: String): String = entry.trimEnd('/').substringAfterLast('/')

    fun matches(rule: MediaRule, item: MediaItem): Boolean = when (rule) {
        MediaRule.Screenshot -> isScreenshot(item)
        MediaRule.ScreenRecording -> isScreenRecording(item)
    }

    /** An image in a `Screenshots/` folder, or named `Screenshot_*`. */
    fun isScreenshot(item: MediaItem): Boolean = !item.isVideo &&
        (item.relativePath.contains("Screenshots/", ignoreCase = true) ||
            item.displayName.startsWith("Screenshot_", ignoreCase = true))

    /**
     * A video named like iOS `RPREPLAY_FINAL*.MP4`, or the Pixel recorder's `screen-YYYYMMDD-HHMMSS.mp4` (Wave 1 QA, tb36),
     * or whose path or name matches `screen[ _-]?record`.
     */
    fun isScreenRecording(item: MediaItem): Boolean {
        if (!item.isVideo) return false
        val name = item.displayName.uppercase()
        return (name.startsWith("RPREPLAY_FINAL") && name.endsWith(".MP4")) ||
            pixelRecording.matches(item.displayName) ||
            screenRecord.containsMatchIn(item.relativePath) ||
            screenRecord.containsMatchIn(item.displayName)
    }

    fun isUnfiled(item: MediaItem): Boolean = defaultFolders.any { it.equals(item.relativePath, ignoreCase = true) }

    /** A JPEG or HEIC named `*.MP.*` or `MVIMG_*`. The storage figures use only this name rule (PRD §1.3). */
    fun isMotionPhoto(item: MediaItem): Boolean {
        if (item.mimeType.lowercase() !in MOTION_MIME_TYPES) return false
        val name = item.displayName.uppercase()
        return ".MP." in name || name.startsWith("MVIMG_")
    }

    /**
     * iOS `detectOrigin` (`Services/PhotoLibraryService.swift:1329-1355`): a screenshot or a camera file is not
     * saved from an app; a marker, a default chat bucket (PRD §3.2) or `Android/media/` makes it saved; any other
     * image is saved, anything else is unknown.
     */
    fun isSavedFromApp(item: MediaItem): Boolean {
        if (isScreenshot(item)) return false
        val name = item.displayName.uppercase()
        val camera = CAMERA_PREFIXES.any { name.startsWith(it) } || name.endsWith(".DNG") ||
            item.relativePath.startsWith("DCIM/Camera/", ignoreCase = true)
        if (camera) return false
        return item.mimeType.startsWith("image/") || hasAppMarker(name) ||
            item.relativePath.startsWith("Android/media/", ignoreCase = true) || chatBucket(item, DEFAULT_CHAT_BUCKETS) != null
    }

    /** iOS `SavedFromAppMarkers.matches` (`Services/SavedFromAppMarkers.swift`). [name] is upper case. */
    private fun hasAppMarker(name: String): Boolean =
        MARKER_PREFIXES.any { name.startsWith(it) } || hasWhatsAppMarker(name) || MARKER_SUBSTRINGS.any { it in name }

    /** `-WA` followed by a digit, as in `IMG-20240101-WA0001.jpg`; a bare `-WA` also matches `Photo-WALL.jpg`. */
    private fun hasWhatsAppMarker(name: String): Boolean {
        var at = name.indexOf("-WA")
        while (at >= 0) {
            if (name.getOrNull(at + 3)?.let { it in '0'..'9' } == true) return true
            at = name.indexOf("-WA", at + 3)
        }
        return false
    }

    private val MOTION_MIME_TYPES = setOf("image/jpeg", "image/heic", "image/heif")
    private val CAMERA_PREFIXES = listOf("IMG_", "DSC", "DSCF", "DJI_", "GOPR", "PXL_", "MVIMG")
    private val MARKER_PREFIXES = listOf("LINE_", "LINE-", "QQ_", "IMO_", "IMO-", "RECEIVED_", "DOWNLOAD", "IMG-")
    private val MARKER_SUBSTRINGS = listOf(
        "WHATSAPP", "FB_IMG", "MESSENGER", "INSTA_", "INSTAGRAM", "TELEGRAM", "SNAPCHAT", "SIGNAL-", "DISCORD",
        "TIKTOK", "MMEXPORT", "WX_CAMERA", "WEIXIN", "WEIBO", "DOUYIN", "KAKAO", "NAVER", "SHAREIT", "VIBER", "ZALO",
    )

    private val screenRecord = Regex("screen[ _-]?record", RegexOption.IGNORE_CASE)
    private val pixelRecording = Regex("screen-\\d{8}-\\d{6}\\.mp4", RegexOption.IGNORE_CASE)
}
