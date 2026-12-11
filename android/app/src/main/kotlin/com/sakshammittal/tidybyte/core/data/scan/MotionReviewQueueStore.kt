package com.sakshammittal.tidybyte.core.data.scan

import com.sakshammittal.tidybyte.core.media.api.MediaAccess
import com.sakshammittal.tidybyte.core.media.api.MediaItem
import com.sakshammittal.tidybyte.core.media.api.MediaRepository
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable

/** One bounded, app-private Motion Review handoff. Navigation saves only the random token, never the ordered IDs. */
class MotionReviewQueueStore(
    private val store: SavedScanStore,
    private val media: MediaRepository,
    private val access: () -> MediaAccess,
    private val mediaStoreVersion: () -> String,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val mutex = Mutex()

    suspend fun start(keys: List<String>): String? = serialized {
        val scope = scope() ?: return@serialized null
        val order = keys.distinct()
        if (order.isEmpty() || order.size > MAX_ENTRIES) return@serialized null
        val found = media.items(order)
        val entries = order.mapNotNull { key -> found[key]?.let { QueueEntry(key, signature(it)) } }
        if (entries.isEmpty() || scope() != scope) return@serialized null
        val token = UUID.randomUUID().toString()
        store.save(NAME, stamp(token, scope), entries, QueueEntry.listSerializer, clock())
        token
    }

    /** Null means no valid handoff. Empty means it was recovered but none of its items is still available. */
    suspend fun resume(token: String): List<MediaItem>? = serialized {
        if (!TOKEN.matches(token)) return@serialized null
        val scope = scope() ?: return@serialized null
        val saved = store.load(NAME, stamp(token, scope), QueueEntry.listSerializer) ?: return@serialized null
        val age = clock() - saved.savedAt
        if (age !in 0..MAX_AGE_MS || saved.value.size > MAX_ENTRIES) {
            store.remove(NAME)
            return@serialized null
        }
        val found = media.items(saved.value.map(QueueEntry::key))
        val visible = saved.value.mapNotNull { entry ->
            found[entry.key]?.takeIf { signature(it) == entry.signature }
        }
        visible.takeIf { scope() == scope }
    }

    private fun scope(): Scope? {
        val before = access()
        if (before == MediaAccess.None) return null
        val version = mediaStoreVersion()
        return Scope(before, version).takeIf { before == access() }
    }

    private fun stamp(token: String, scope: Scope) = "$token:${scope.access}:${scope.version}"

    private fun signature(item: MediaItem): String {
        // Length framing keeps all fields distinct, even for filenames containing separators.
        val values = listOf(item.key, item.displayName, item.mimeType, item.sizeBytes, item.dateTakenMs,
            item.dateModifiedMs, item.generationModified)
        val input = values.joinToString("") { value ->
            if (value == null) "-1:" else value.toString().let { "${it.length}:$it" }
        }
        val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray())
        return buildString(digest.size * 2) {
            digest.forEach { byte ->
                val value = byte.toInt() and 0xff
                append(HEX[value ushr 4])
                append(HEX[value and 0x0f])
            }
        }
    }

    private suspend fun <T> serialized(block: suspend () -> T): T =
        mutex.withLock { withContext(Dispatchers.IO) { block() } }

    private data class Scope(val access: MediaAccess, val version: String)

    @Serializable
    private data class QueueEntry(val key: String, val signature: String) {
        companion object {
            val listSerializer = kotlinx.serialization.builtins.ListSerializer(serializer())
        }
    }

    private companion object {
        const val NAME = "active-motion-review"
        const val HEX = "0123456789abcdef"
        const val MAX_ENTRIES = 100_000
        const val MAX_AGE_MS = 7L * 24 * 60 * 60 * 1_000
        val TOKEN = Regex("[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}")
    }
}
