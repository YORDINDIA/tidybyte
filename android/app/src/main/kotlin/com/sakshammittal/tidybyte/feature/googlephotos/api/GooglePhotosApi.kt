package com.sakshammittal.tidybyte.feature.googlephotos.api

import java.net.URLEncoder
import java.time.Instant
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** OAuth scopes: the picker (read the items the user picks) and Drive `about` (the storage quota). PRD §8 step 1. */
const val PICKER_SCOPE = "https://www.googleapis.com/auth/photospicker.mediaitems.readonly"
const val DRIVE_FILE_SCOPE = "https://www.googleapis.com/auth/drive.file"

private const val SESSIONS_URL = "https://photospicker.googleapis.com/v1/sessions"
private const val MEDIA_ITEMS_URL = "https://photospicker.googleapis.com/v1/mediaItems"
const val QUOTA_URL = "https://www.googleapis.com/drive/v3/about?fields=storageQuota"

/** A picker session. [pickerUri] is empty when the response has none. [pollIntervalMs] is at least 1 s (iOS floor). */
data class PickerSession(
    val id: String,
    val pickerUri: String,
    val pollIntervalMs: Long,
    val timeoutMs: Long,
    val mediaItemsSet: Boolean,
)

/** One picked item. [baseUrl] is valid for about 60 minutes. The file size is not in the listing (HEAD request). */
data class CloudItem(
    val id: String,
    val isVideo: Boolean,
    val createTimeMs: Long?,
    val filename: String,
    val mimeType: String,
    val width: Int,
    val height: Int,
    val baseUrl: String,
)

/** Drive storage. A null [limit] means unlimited. Photos and Gmail is the usage that is not Drive or Drive trash. */
data class StorageQuota(val limit: Long?, val usage: Long, val usageInDrive: Long, val usageInDriveTrash: Long) {
    val photosAndGmail: Long get() = maxOf(0L, usage - usageInDrive - usageInDriveTrash)
}

/** Errors the app shows. [Unauthorized] (401) means: authorize again once, then retry. */
sealed class GooglePhotosError(message: String) : Exception(message) {
    data object NoNetwork : GooglePhotosError("no network")
    data object Unauthorized : GooglePhotosError("401")
    data class Http(val code: Int) : GooglePhotosError("HTTP $code")
    data object PickerTimeout : GooglePhotosError("picker timeout")
    data object NoPickerLink : GooglePhotosError("no picker link")
    data object ConsentCancelled : GooglePhotosError("consent cancelled")
    data object SignedOut : GooglePhotosError("signed out")
    data class Failed(val detail: String) : GooglePhotosError(detail)
}

private val json = Json { ignoreUnknownKeys = true }

@Serializable private class SessionJson(
    val id: String,
    val pickerUri: String? = null,
    val pollingConfig: PollingJson? = null,
    val mediaItemsSet: Boolean? = null,
)
@Serializable private class PollingJson(val pollInterval: String? = null, val timeoutIn: String? = null)
@Serializable private class PageJson(val mediaItems: List<ItemJson>? = null, val nextPageToken: String? = null)
@Serializable private class ItemJson(val id: String, val createTime: String? = null, val type: String? = null, val mediaFile: FileJson? = null)
@Serializable private class FileJson(
    val baseUrl: String? = null,
    val mimeType: String? = null,
    val filename: String? = null,
    val mediaFileMetadata: MetadataJson? = null,
)
@Serializable private class MetadataJson(val width: Int? = null, val height: Int? = null)
@Serializable private class AboutJson(val storageQuota: QuotaJson? = null)
@Serializable private class QuotaJson(val limit: String? = null, val usage: String? = null, val usageInDrive: String? = null, val usageInDriveTrash: String? = null)

/** The URL of the picker session: POST creates it, GET polls it, DELETE ends it. */
fun sessionsUrl(): String = SESSIONS_URL

fun sessionUrl(id: String): String = "$SESSIONS_URL/${encode(id)}"

/** Page size 100. The page token is encoded, so a `+` reaches the server as `%2B`. */
fun mediaItemsUrl(sessionId: String, pageToken: String?): String {
    val query = buildString {
        append("sessionId=").append(encode(sessionId)).append("&pageSize=100")
        if (!pageToken.isNullOrEmpty()) append("&pageToken=").append(encode(pageToken))
    }
    return "$MEDIA_ITEMS_URL?$query"
}

/** The 512 px preview (for the scan) and the 160 px thumbnail (for the review sheet). */
fun previewUrl(item: CloudItem): String = "${item.baseUrl}=w512-h512"

fun thumbnailUrl(item: CloudItem): String = "${item.baseUrl}=w160-h160"

/** The original bytes: `=dv` for a video, `=d` for a photo. The HEAD request on this URL gives the size. */
fun originalUrl(item: CloudItem): String = item.baseUrl + if (item.isVideo) "=dv" else "=d"

fun parseSession(text: String): PickerSession {
    val s = json.decodeFromString<SessionJson>(text)
    return PickerSession(
        id = s.id,
        pickerUri = s.pickerUri.orEmpty(),
        pollIntervalMs = maxOf(1_000L, (parseSeconds(s.pollingConfig?.pollInterval) ?: 3.0).times(1000).toLong()),
        timeoutMs = ((parseSeconds(s.pollingConfig?.timeoutIn) ?: 1800.0) * 1000).toLong(),
        mediaItemsSet = s.mediaItemsSet == true,
    )
}

/** One page of picked items, and the token of the next page. Items without a `baseUrl` are dropped. */
data class ItemsPage(val items: List<CloudItem>, val nextPageToken: String?)

fun parsePage(text: String): ItemsPage {
    val page = json.decodeFromString<PageJson>(text)
    val items = page.mediaItems.orEmpty().mapNotNull { item ->
        val file = item.mediaFile ?: return@mapNotNull null
        val baseUrl = file.baseUrl ?: return@mapNotNull null
        CloudItem(
            id = item.id,
            isVideo = item.type == "VIDEO",
            createTimeMs = parseTime(item.createTime),
            filename = file.filename.orEmpty(),
            mimeType = file.mimeType.orEmpty(),
            width = file.mediaFileMetadata?.width ?: 0,
            height = file.mediaFileMetadata?.height ?: 0,
            baseUrl = baseUrl,
        )
    }
    return ItemsPage(items, page.nextPageToken?.takeIf { it.isNotEmpty() })
}

/** Quota numbers are JSON strings. A missing usage is 0, a missing limit is unlimited. */
fun parseQuota(text: String): StorageQuota {
    val q = json.decodeFromString<AboutJson>(text).storageQuota ?: QuotaJson()
    fun bytes(v: String?) = v?.toLongOrNull() ?: 0L
    return StorageQuota(
        limit = q.limit?.toLongOrNull(),
        usage = bytes(q.usage),
        usageInDrive = bytes(q.usageInDrive),
        usageInDriveTrash = bytes(q.usageInDriveTrash),
    )
}

/** A protobuf duration string such as `3s` or `12.5s`. Null when it has no trailing `s` or is not a number. */
fun parseSeconds(text: String?): Double? {
    val t = text?.trim() ?: return null
    if (!t.endsWith("s")) return null
    return t.dropLast(1).toDoubleOrNull()
}

/** The created time as epoch ms, from ISO 8601 (with or without fractional seconds). */
fun parseTime(text: String?): Long? = text?.let { runCatching { Instant.parse(it).toEpochMilli() }.getOrNull() }

/**
 * Lists every page of a session. [fetchPage] takes the token of the page (null for the first) and returns its body.
 * A token that comes back twice stops the loop with an error, so a server bug cannot loop forever (iOS `seenTokens`).
 */
suspend fun listAllItems(fetchPage: suspend (String?) -> String): List<CloudItem> {
    val items = mutableListOf<CloudItem>()
    val seen = HashSet<String>()
    var token: String? = null
    do {
        val page = parsePage(fetchPage(token))
        items += page.items
        val next = page.nextPageToken
        if (next != null && !seen.add(next)) throw GooglePhotosError.Failed("The picker repeated a page token.")
        token = next
    } while (token != null)
    return items
}

private fun encode(value: String): String = URLEncoder.encode(value, "UTF-8")
