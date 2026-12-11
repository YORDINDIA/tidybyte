package com.sakshammittal.tidybyte.core.work.snapshot

import com.sakshammittal.tidybyte.core.data.scan.SavedScanStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.serialization.Serializable

/** Everything the widget shows (PRD §7). The widget reads only this. Times are epoch ms. */
@Serializable
data class WidgetSnapshot(
    val capturedAt: Long,
    val usedBytes: Long,
    val totalBytes: Long,
    val screenshotCount: Int,
    val screenshotBytes: Long,
    val largeFileCount: Int,
    val largeFileBytes: Long,
    val reclaimableBytes: Long,
    val lifetimeFreedBytes: Long,
    val lifetimeItemCount: Int,
)

/**
 * The widget snapshot as one JSON file, through a [SavedScanStore] on its own folder (`filesDir/widget`, not
 * `filesDir/scans`, which Clear Saved Scans deletes). One file replaced by one rename means the widget never reads
 * fields from two snapshots; `Preferences` writes one key per edit, so it could.
 */
class WidgetSnapshotStore(private val store: SavedScanStore) {
    private val revision = MutableStateFlow(0L)

    /** An active Glance composition must reload after a write; updateAll alone does not restart its session. */
    val updates = revision.map { load() }

    suspend fun save(snapshot: WidgetSnapshot) {
        store.save(NAME, STAMP, snapshot, WidgetSnapshot.serializer(), snapshot.capturedAt)
        revision.update { it + 1 }
    }

    /** Null before the first snapshot, or when the file is unreadable. */
    suspend fun load(): WidgetSnapshot? = store.load(NAME, STAMP, WidgetSnapshot.serializer())?.value

    private companion object {
        const val NAME = "snapshot"
        const val STAMP = "widget"
    }
}
