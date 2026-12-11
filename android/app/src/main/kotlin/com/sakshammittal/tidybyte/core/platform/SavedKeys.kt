package com.sakshammittal.tidybyte.core.platform

import android.os.Bundle

/**
 * Packs `volume:id` asset keys for a `SavedStateHandle`. Strings cost about 50 bytes a key in the parcel, so 25,000 of
 * them pass the Binder limit; here a key costs 8 bytes (one Long) plus a run entry when its volume differs from the
 * key before it. The order is kept. A key that does not parse is left out, so it is unmarked after a recreation.
 */
object SavedKeys {
    private const val VOLUMES = "volumes"
    private const val RUNS = "runs"
    private const val IDS = "ids"

    /** [keys] in order: runs of one volume share one entry. */
    fun pack(keys: Iterable<String>): Bundle {
        val volumes = ArrayList<String>()
        var runs = IntArray(8)
        var ids = LongArray(if (keys is Collection<*>) keys.size else 16)
        var count = 0
        for (key in keys) {
            val separator = key.lastIndexOf(':')
            if (separator <= 0) continue
            val id = key.substring(separator + 1).toLongOrNull() ?: continue
            val volume = key.substring(0, separator)
            if (volumes.lastOrNull() != volume) {
                if (volumes.size == runs.size) runs = runs.copyOf(runs.size * 2)
                volumes += volume
            }
            runs[volumes.lastIndex]++
            if (count == ids.size) ids = ids.copyOf(maxOf(16, ids.size * 2))
            ids[count++] = id
        }
        return Bundle().apply {
            putStringArrayList(VOLUMES, volumes)
            putIntArray(RUNS, runs.copyOf(volumes.size))
            putLongArray(IDS, ids.copyOf(count))
        }
    }

    /** A set whose order does not matter: grouped by volume first, so each volume is one run. */
    fun packSet(keys: Collection<String>): Bundle = pack(keys.groupBy { it.substringBeforeLast(':') }.values.flatten())

    /** The keys [saved] holds, in order. Also reads a plain string list (state saved by an earlier build). */
    fun unpack(saved: Any?): List<String> = when (saved) {
        is Bundle -> {
            val volumes = saved.getStringArrayList(VOLUMES)
            val runs = saved.getIntArray(RUNS)
            val ids = saved.getLongArray(IDS)
            if (volumes == null || runs == null || ids == null || runs.size != volumes.size || runs.sum() != ids.size) {
                emptyList()
            } else {
                val keys = ArrayList<String>(ids.size)
                var next = 0
                for ((index, volume) in volumes.withIndex()) {
                    repeat(runs[index]) { keys += "$volume:${ids[next++]}" }
                }
                keys
            }
        }
        is List<*> -> saved.filterIsInstance<String>()
        else -> emptyList()
    }
}
