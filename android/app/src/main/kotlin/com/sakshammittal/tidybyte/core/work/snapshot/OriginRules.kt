package com.sakshammittal.tidybyte.core.work.snapshot

import com.sakshammittal.tidybyte.core.media.api.MediaItem
import com.sakshammittal.tidybyte.core.media.api.MediaQueries

/**
 * The PRD §1.3 motion-photo name rule and origin rule that the storage figures need.
 * shortcut: these rules belong in `MediaQueries` (a frozen `*.api` file), move them there when the CR lands.
 */
internal object OriginRules {
    /** A JPEG or HEIC named `*.MP.*` or `MVIMG_*`. The storage figures use only this name rule (PRD §1.3). */
    fun isMotionPhoto(item: MediaItem): Boolean {
        if (item.mimeType.lowercase() !in MOTION_MIME_TYPES) return false
        val name = item.displayName.uppercase()
        return ".MP." in name || name.startsWith("MVIMG_")
    }

    /**
     * iOS `detectOrigin` (`Services/PhotoLibraryService.swift:1329-1355`): a screenshot or a camera file is not
     * saved from an app; a marker or `Android/media/` makes it saved; any other image is saved, anything else is
     * unknown.
     */
    fun isSavedFromApp(item: MediaItem): Boolean {
        if (MediaQueries.isScreenshot(item)) return false
        val name = item.displayName.uppercase()
        val camera = CAMERA_PREFIXES.any { name.startsWith(it) } || name.endsWith(".DNG") ||
            item.relativePath.startsWith("DCIM/Camera/", ignoreCase = true)
        if (camera) return false
        // shortcut: no chat-bucket rule (PRD §3.2) yet, so a chat video with no marker is unknown, add it with AND-32.
        return item.mimeType.startsWith("image/") || hasAppMarker(name) ||
            item.relativePath.startsWith("Android/media/", ignoreCase = true)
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
}
