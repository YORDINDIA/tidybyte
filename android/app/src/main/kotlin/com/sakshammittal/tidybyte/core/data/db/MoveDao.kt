package com.sakshammittal.tidybyte.core.data.db

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

/** The folder-move queue. A swipe queues through `DeckDao.record`; [upsert] is for reverse moves. */
@Dao
interface MoveDao {
    /** Reverse moves only: the key already has an `asset_fingerprint` row from its `DeckDao.record`. */
    @Upsert
    suspend fun upsert(move: PendingMove)

    @Query("SELECT * FROM pending_move WHERE assetKey = :key")
    suspend fun get(key: String): PendingMove?

    @Query("SELECT * FROM pending_move WHERE state = 'Queued' ORDER BY createdAt")
    suspend fun queued(): List<PendingMove>

    @Query("SELECT * FROM pending_move WHERE state = 'Queued' AND sessionId = :sessionId ORDER BY createdAt")
    suspend fun queuedInSession(sessionId: String): List<PendingMove>

    /** [queuedInSession] as it changes: the swipe completion screen's moves block. */
    @Query("SELECT * FROM pending_move WHERE state = 'Queued' AND sessionId = :sessionId ORDER BY createdAt")
    fun observeQueuedInSession(sessionId: String): Flow<List<PendingMove>>

    @Query("SELECT * FROM pending_move WHERE state = 'Failed' ORDER BY createdAt")
    suspend fun failed(): List<PendingMove>

    /** The "N moves waiting" banner. */
    @Query("SELECT COUNT(*) FROM pending_move WHERE state = 'Queued'")
    fun queuedCount(): Flow<Int>

    /** The "Couldn't move N items." line. */
    @Query("SELECT COUNT(*) FROM pending_move WHERE state = 'Failed'")
    fun failedCount(): Flow<Int>

    /** Start Over is off while the deck has queued moves. */
    @Query("SELECT COUNT(*) FROM pending_move WHERE state = 'Queued' AND deckKey = :deckKey")
    suspend fun queuedCountInDeck(deckKey: String): Int

    /** [queuedCountInDeck] as it changes: the swipe session's Start Over button. */
    @Query("SELECT COUNT(*) FROM pending_move WHERE state = 'Queued' AND deckKey = :deckKey")
    fun observeQueuedCountInDeck(deckKey: String): Flow<Int>

    @Query("UPDATE pending_move SET state = 'Applied', appliedAt = :at WHERE assetKey = :key")
    suspend fun markApplied(key: String, at: Long)

    @Query("UPDATE pending_move SET state = 'Failed' WHERE assetKey = :key")
    suspend fun markFailed(key: String)

    /** Retry: failed rows go back to the queue. */
    @Query("UPDATE pending_move SET state = 'Queued' WHERE state = 'Failed'")
    suspend fun requeueFailed()

    /** Undo before apply. An applied or failed row stays. */
    @Query("DELETE FROM pending_move WHERE assetKey = :key AND state = 'Queued'")
    suspend fun deleteQueued(key: String)

    /** Undo of a move that failed: the file never left. */
    @Query("DELETE FROM pending_move WHERE assetKey = :key AND state = 'Failed'")
    suspend fun deleteFailed(key: String)

    /** A confirmed reverse move: the file is back where it was. */
    @Query("DELETE FROM pending_move WHERE assetKey = :key AND state = 'Applied'")
    suspend fun deleteApplied(key: String)

    /** The banner's Discard, for the keys it read; at most `MAX_SQL_ARGS` keys. */
    @Query("DELETE FROM pending_move WHERE state = 'Queued' AND assetKey IN (:keys)")
    suspend fun deleteQueued(keys: List<String>)

    /** The banner's Discard. */
    @Query("DELETE FROM pending_move WHERE state = 'Queued'")
    suspend fun deleteAllQueued()
}
