package com.sakshammittal.tidybyte.core.data.scan

import com.sakshammittal.tidybyte.core.data.api.Saved
import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * One JSON file per name in [dir] (`filesDir/scans`). A load returns null when the file is missing, unreadable,
 * from another [FORMAT_VERSION], or saved with another stamp. Calls run one at a time, in call order.
 */
class SavedScanStore(private val dir: File, private val json: Json = Json) {
    private val mutex = Mutex()

    suspend fun <T> save(name: String, stamp: String, value: T, serializer: KSerializer<T>, nowMs: Long = System.currentTimeMillis()) =
        io {
            val text = json.encodeToString(Envelope.serializer(serializer), Envelope(FORMAT_VERSION, nowMs, stamp, value))
            dir.mkdirs()
            val tmp = File(dir, "$name.json.tmp")
            tmp.writeText(text)
            // rename replaces the old file in one step, so a crash never leaves half a file. An IOException, so
            // callers that survive a full disk catch this too.
            if (!tmp.renameTo(file(name))) throw IOException("Could not save $name")
        }

    suspend fun <T> load(name: String, stamp: String, serializer: KSerializer<T>): Saved<T>? = io {
        val envelope = runCatching {
            json.decodeFromString(Envelope.serializer(serializer), file(name).readText())
        }.getOrNull()
        envelope?.takeIf { it.version == FORMAT_VERSION && it.stamp == stamp }?.let { Saved(it.payload, it.savedAt) }
    }

    suspend fun remove(name: String) {
        io { file(name).delete() }
    }

    /** Settings > Clear Saved Scans. */
    suspend fun clear() {
        io { dir.deleteRecursively() }
    }

    private fun file(name: String) = File(dir, "$name.json")

    private suspend fun <R> io(block: () -> R): R = mutex.withLock { withContext(Dispatchers.IO) { block() } }

    @Serializable
    private class Envelope<T>(val version: Int, val savedAt: Long, val stamp: String, val payload: T)

    companion object {
        /** Bump when a payload changes shape: older files then stop loading. */
        const val FORMAT_VERSION = 1
    }
}
