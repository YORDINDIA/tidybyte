package com.sakshammittal.tidybyte.core.data.db

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import com.sakshammittal.tidybyte.core.data.api.CleanupKind
import com.sakshammittal.tidybyte.core.media.api.DeckDecision
import com.sakshammittal.tidybyte.core.media.api.MediaItem
import com.sakshammittal.tidybyte.core.media.api.SwipeDecision

// Room stores every enum below by name: never rename a constant. Every key column holds `<volume>:<_ID>`.

/** App-wide swipe history ("Not Swiped Yet"), one row per asset (iOS upserts). A mark never writes one. */
@Entity(tableName = "swipe_record")
data class SwipeRecord(
    @PrimaryKey val assetKey: String,
    val decision: SwipeDecision,
    /** `RELATIVE_PATH` of the target folder for `AddedToAlbum`. */
    val albumPath: String?,
    val swipedAt: Long,
)

/** One decision in one saved deck. It also holds the delete marks, which `swipe_record` leaves out. */
@Entity(
    tableName = "swipe_deck_entry",
    primaryKeys = ["deckKey", "assetKey"],
    indices = [Index("assetKey"), Index("decision")],
)
data class SwipeDeckEntry(val deckKey: String, val assetKey: String, val decision: DeckDecision, val decidedAt: Long)

/** State of a queued folder move. */
enum class MoveState { Queued, Applied, Failed }

/**
 * A folder move, queued in a session and applied at its end. One row per asset. [fromRelativePath] makes undo
 * after apply possible. [deckKey] is null for a session without a saved deck.
 */
@Entity(tableName = "pending_move", indices = [Index("deckKey"), Index("state")])
data class PendingMove(
    @PrimaryKey val assetKey: String,
    val deckKey: String?,
    val sessionId: String,
    val fromRelativePath: String,
    val toRelativePath: String,
    val state: MoveState,
    val createdAt: Long,
    val appliedAt: Long?,
)

/** What a stored key pointed at. Re-checked before every trash or move (PRD §1.1). */
@Entity(tableName = "asset_fingerprint")
data class AssetFingerprint(
    @PrimaryKey val assetKey: String,
    val sizeBytes: Long,
    val dateTakenMs: Long?,
    val displayName: String,
    val mimeType: String,
) {
    companion object {
        fun of(item: MediaItem) = AssetFingerprint(item.key, item.sizeBytes, item.dateTakenMs, item.displayName, item.mimeType)
    }
}

/** Compression outcome (iOS `CompressionOutcome`). `Kept` = both versions stay; terminal like the others. */
enum class CompressionOutcome { Pending, Completed, Skipped, Failed, Kept }

/** What was compressed. `MotionPhoto` and `Still` are the iOS `livePhoto` and `still`. */
enum class CompressionMediaType { Video, Photo, MotionPhoto, Still }

/** The crash-safe compression journal and history (iOS `CompressionRecord`). Only `Completed` rows count as savings. */
@Entity(tableName = "compression_record", indices = [Index("originalKey"), Index("outcome")])
data class CompressionRecord(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val originalKey: String,
    val replacementKey: String?,
    val mediaType: CompressionMediaType,
    val originalSizeBytes: Long,
    val compressedSizeBytes: Long,
    val preset: String,
    val outcome: CompressionOutcome,
    /** True once the save that creates the replacement began; a copy may exist even without [replacementKey]. */
    val saveAttempted: Boolean,
    /** True when the batch meant to trash the original after the copy is saved. */
    val deletesOriginal: Boolean,
    val compressedAt: Long,
) {
    val savedBytes: Long get() = if (outcome == CompressionOutcome.Completed) maxOf(0L, originalSizeBytes - compressedSizeBytes) else 0L
}

/**
 * One storage snapshot per local day. [day] = `LocalDate.toEpochDay()` of [capturedAt] in the device zone at
 * capture. [usedBytes] and [totalBytes] are device storage (`StorageStatsManager`); the rest are library buckets.
 */
@Entity(tableName = "storage_snapshot")
data class StorageSnapshot(
    @PrimaryKey val day: Long,
    val capturedAt: Long,
    val usedBytes: Long,
    val totalBytes: Long,
    val photoBytes: Long,
    val videoBytes: Long,
    val screenshotBytes: Long,
    val motionPhotoBytes: Long,
    val otherBytes: Long,
    /** The "You Could Free" total (PRD §4.1). */
    val reclaimableBytes: Long,
)

/** One ledger row. Append-only. A `Restored` row has negative [itemCount] and [freedBytes]. */
@Entity(tableName = "cleanup_activity", indices = [Index("recordedAt")])
data class CleanupActivityRecord(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val kind: CleanupKind,
    val itemCount: Int,
    val freedBytes: Long,
    val recordedAt: Long,
)
