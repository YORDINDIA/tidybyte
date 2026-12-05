package com.sakshammittal.tidybyte.feature.cleanup.chatmedia

import com.sakshammittal.tidybyte.core.media.api.MediaItem

// shortcut: the list and the matcher live here until the CR in the W5-D report moves them to `MediaQueries` (and
// `isSavedFromApp` uses them); then delete this file and call the core ones.

/** The chat buckets of PRD §3.2, used while `chatAlbumIDs` is unset. */
val DEFAULT_CHAT_BUCKETS = listOf(
    "WhatsApp Images", "WhatsApp Video", "WhatsApp Animated Gifs",
    "WhatsApp Business Images", "WhatsApp Business Video",
    "Telegram Images", "Telegram Video",
    "Signal", "Messenger", "LINE", "WeiXin", "WeChat",
    "Viber Images", "Viber Videos",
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
