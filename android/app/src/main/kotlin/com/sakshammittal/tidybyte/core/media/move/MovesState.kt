package com.sakshammittal.tidybyte.core.media.move

import com.sakshammittal.tidybyte.core.data.db.DeckDao
import com.sakshammittal.tidybyte.core.data.db.MAX_SQL_ARGS
import com.sakshammittal.tidybyte.core.data.db.MoveDao
import com.sakshammittal.tidybyte.core.media.api.MediaMutations
import com.sakshammittal.tidybyte.core.media.api.MutationResult
import kotlinx.coroutines.flow.Flow

/** The Swipe home "N moves waiting" banner (PRD §2.6): counts and the three actions. */
class MovesState(private val moves: MoveDao, private val deck: DeckDao, private val mutations: MediaMutations) {
    val queuedCount: Flow<Int> = moves.queuedCount()
    val failedCount: Flow<Int> = moves.failedCount()

    /** "Move now": every queued move, from any session. `dropped` = keys that changed since they were filed (PRD §2.6). */
    suspend fun applyAll(): MutationResult = mutations.applyPendingMoves(null)

    /** "Retry": failed rows go back to the queue, then everything queued is applied. */
    suspend fun retryFailed(): MutationResult {
        moves.requeueFailed()
        return applyAll()
    }

    /**
     * "Discard": forgets the queued album decisions as an undo before apply does (PRD §2.7): the swipe record, the deck
     * entry, then the move row, so a crash in between never leaves a filed item with no move. Files do not change.
     */
    suspend fun discardAll() {
        val rows = moves.queued()
        val keys = rows.map { it.assetKey }
        deck.deleteRecords(keys)
        rows.filter { it.deckKey != null }.groupBy({ it.deckKey!! }, { it.assetKey }).forEach { (deckKey, inDeck) ->
            deck.remove(inDeck, deckKey)
        }
        keys.chunked(MAX_SQL_ARGS).forEach { moves.deleteQueued(it) }
    }
}
