package com.sakshammittal.tidybyte.core.platform

import android.os.Bundle

/**
 * Packs `volume:id` asset keys for a `SavedStateHandle`. Strings cost about 50 bytes a key in the parcel, so 25,000 of
 * them pass the Binder limit; here a key costs 9 bytes (one Long and one volume index byte), however the volumes
 * interleave, so 25,000 keys stay near 225 KB. The order is kept. A key that does not parse is left out, and so is a key
 * on a 257th distinct volume, so either is unmarked after a recreation (fewer marks, never more).
 */
object SavedKeys {
    private const val VOLUMES = "volumes"
    private const val VOLUME_OF = "volumeOf"
    private const val IDS = "ids"
    private const val MAX_VOLUMES = 256

    /** [keys] in order. */
    fun pack(keys: Iterable<String>): Bundle {
        val volumes = ArrayList<String>()
        val indexOf = HashMap<String, Int>()
        val capacity = if (keys is Collection<*>) keys.size else 16
        var volumeOf = ByteArray(capacity)
        var ids = LongArray(capacity)
        var count = 0
        for (key in keys) {
            val separator = key.lastIndexOf(':')
            if (separator <= 0) continue
            val id = key.substring(separator + 1).toLongOrNull() ?: continue
            val volume = key.substring(0, separator)
            val index = indexOf[volume] ?: if (volumes.size < MAX_VOLUMES) {
                volumes += volume
                volumes.lastIndex.also { indexOf[volume] = it }
            } else {
                continue
            }
            if (count == ids.size) {
                val grown = maxOf(16, ids.size * 2)
                ids = ids.copyOf(grown)
                volumeOf = volumeOf.copyOf(grown)
            }
            volumeOf[count] = index.toByte()
            ids[count++] = id
        }
        return Bundle().apply {
            putStringArrayList(VOLUMES, volumes)
            putByteArray(VOLUME_OF, volumeOf.copyOf(count))
            putLongArray(IDS, ids.copyOf(count))
        }
    }

    /** The keys [saved] holds, in order. Also reads a plain string list (state saved by an earlier build). */
    fun unpack(saved: Any?): List<String> = when (saved) {
        is Bundle -> {
            val volumes = saved.getStringArrayList(VOLUMES)
            val volumeOf = saved.getByteArray(VOLUME_OF)
            val ids = saved.getLongArray(IDS)
            if (volumes == null || volumeOf == null || ids == null || volumeOf.size != ids.size ||
                volumeOf.any { (it.toInt() and 0xFF) >= volumes.size }
            ) {
                // Damaged: no keys, never other keys.
                emptyList()
            } else {
                ids.indices.map { i -> "${volumes[volumeOf[i].toInt() and 0xFF]}:${ids[i]}" }
            }
        }
        is List<*> -> saved.filterIsInstance<String>()
        else -> emptyList()
    }
}
