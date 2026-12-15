package com.sakshammittal.tidybyte.feature.storage

import android.os.Bundle
import android.util.Log
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.sakshammittal.tidybyte.core.data.api.CleanupKind
import com.sakshammittal.tidybyte.core.data.api.DeletionNotice
import com.sakshammittal.tidybyte.core.media.api.MediaItem
import com.sakshammittal.tidybyte.core.media.api.MediaRepository
import com.sakshammittal.tidybyte.core.media.api.TrashedItem
import com.sakshammittal.tidybyte.core.media.delete.CleanupDeleteFlow
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** One trashed row with its days left (null when the row has no expiry). */
data class TrashRow(val item: MediaItem, val expiresAtSec: Long?, val daysLeft: Int?)

data class RecentlyDeletedState(
    /** Soonest expiry first. */
    val rows: List<TrashRow> = emptyList(),
    val selected: Set<String> = emptySet(),
    val loaded: Boolean = false,
    val restoring: Boolean = false,
    /** Items the last Restore put back. Zero after a cancelled dialog. */
    val restored: Int = 0,
    val readFailed: Boolean = false,
) {
    /** Null when a size is unknown, so the total shows "Size unknown" (SAFE-19). */
    val totalBytes: Long? get() = knownTotal(rows.map { it.item })
}

/**
 * Recently deleted (AND-50, PRD §4.2). Restore sends exactly the selected items through [flow], which records the
 * restored part as a negative ledger row (SAFE-20). The screen has no permanent delete (SAFE-04). Selection is kept in
 * [handle], so a rotation keeps it.
 */
class RecentlyDeletedViewModel(
    private val handle: SavedStateHandle,
    private val media: MediaRepository,
    private val flow: CleanupDeleteFlow,
    private val appScope: CoroutineScope,
    private val nowSec: () -> Long = { System.currentTimeMillis() / 1000 },
) : ViewModel() {
    private val items = MutableStateFlow<List<TrashedItem>>(emptyList())
    private enum class ReadState { Loading, Ready, Failed }

    private val readState = MutableStateFlow(ReadState.Loading)
    private val refresh = MutableStateFlow(0)
    private val restoring = MutableStateFlow(false)
    private val restored = MutableStateFlow(0)
    private val selected = MutableStateFlow(readSelection())

    val state: StateFlow<RecentlyDeletedState> = combine(items, readState, restoring, restored, selected) { list, read, busy, count, picked ->
        val now = nowSec()
        val rows = list.map { trashed ->
            TrashRow(trashed.item, trashed.expiresAtSec, trashed.expiresAtSec?.let { daysLeft(it, now) })
        }
        val keys = rows.map { it.item.key }.toSet()
        RecentlyDeletedState(
            rows = rows,
            selected = picked.filter { it in keys }.toSet(),
            loaded = read == ReadState.Ready,
            readFailed = read == ReadState.Failed,
            restoring = busy,
            restored = count,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), RecentlyDeletedState())

    init {
        if (handle.get<Any>(SELECTED_KEY) is List<*>) saveSelection(selected.value)
        // epoch is a StateFlow, so the first read starts at once. A trash or restore elsewhere reads again.
        viewModelScope.launch {
            combine(media.epoch, refresh) { _, _ -> Unit }.collectLatest { reload() }
        }
    }

    fun retry() {
        if (readState.value != ReadState.Failed) return
        readState.value = ReadState.Loading
        refresh.value++
    }

    fun toggle(key: String) {
        val current = selected.value
        saveSelection(if (key in current) current - key else current + key)
    }

    fun selectAll() {
        saveSelection(items.value.mapTo(HashSet()) { it.item.key })
    }

    fun clearSelection() {
        saveSelection(emptySet())
    }

    /** Un-trashes exactly the selected rows. A cancelled dialog restores nothing and keeps the selection; so does a failed chunk. */
    fun restoreSelected() {
        val chosen = items.value.map { it.item }.filter { it.key in selected.value }
        if (readState.value != ReadState.Ready || chosen.isEmpty() || restoring.value) return
        appScope.launch {
            restoring.value = true
            try {
                // The kind is not stored: a restore writes its own Restored row (CleanupDeleteFlow.restore).
                val result = flow.restore(DeletionNotice(CleanupKind.Restored, chosen, restoreItems = chosen))
                restored.value = result.affected.size
                // Only the confirmed part leaves the selection: a cancelled or failed later chunk stays marked (SAFE-08).
                if (result.affected.isNotEmpty()) saveSelection(selected.value - result.affected)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Restore failed", e)
            } finally {
                restoring.value = false
                refresh.value++
            }
        }
    }

    private fun readSelection(): Set<String> = when (val saved = handle.get<Any>(SELECTED_KEY)) {
        is Bundle -> buildSet {
            for (volume in saved.keySet()) {
                saved.getLongArray(volume)?.forEach { add("$volume:$it") }
            }
        }
        is List<*> -> saved.filterIsInstance<String>().toSet()
        else -> emptySet()
    }

    private fun saveSelection(keys: Set<String>) {
        val idsByVolume = mutableMapOf<String, MutableList<Long>>()
        for (key in keys) {
            val separator = key.lastIndexOf(':')
            if (separator <= 0) continue
            val id = key.substring(separator + 1).toLongOrNull() ?: continue
            idsByVolume.getOrPut(key.substring(0, separator)) { ArrayList() }.add(id)
        }
        // Keep large Select All results below the saved-state transaction limit.
        handle[SELECTED_KEY] = Bundle().apply {
            for ((volume, ids) in idsByVolume) putLongArray(volume, ids.toLongArray())
        }
        selected.value = keys
    }

    private suspend fun reload() {
        try {
            items.value = media.trashed()
            readState.value = ReadState.Ready
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Keep the selection for retry. A failed query cannot confirm that the trash is empty.
            readState.value = ReadState.Failed
            Log.e(TAG, "Trash read failed", e)
        }
    }

    private companion object {
        const val TAG = "RecentlyDeleted"
        const val SELECTED_KEY = "selected"
        const val DAY_SECONDS = 86_400L

        /** Whole days, rounded up, never below zero: a row that expires in 2 hours says 1 day. */
        fun daysLeft(expiresAtSec: Long, nowSec: Long): Int =
            ((expiresAtSec - nowSec + DAY_SECONDS - 1) / DAY_SECONDS).coerceAtLeast(0L).toInt()
    }
}
