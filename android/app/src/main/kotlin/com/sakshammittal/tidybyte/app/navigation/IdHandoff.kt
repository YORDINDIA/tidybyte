package com.sakshammittal.tidybyte.app.navigation

import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Holds key lists in memory so a route carries only a handoff key: 25k keys in saved state overflow the Binder
 * limit. Lost on process death; [take] then returns null.
 */
class IdHandoff {
    private val lists = ConcurrentHashMap<String, List<String>>()

    fun put(keys: List<String>): String = UUID.randomUUID().toString().also { lists[it] = keys }

    /** Returns the list once and forgets it. */
    fun take(handoffKey: String): List<String>? = lists.remove(handoffKey)
}
