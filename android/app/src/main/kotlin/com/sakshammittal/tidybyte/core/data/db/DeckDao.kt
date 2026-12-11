package com.sakshammittal.tidybyte.core.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import com.sakshammittal.tidybyte.core.media.api.DeckDecision
import kotlinx.coroutines.flow.Flow

/** Below SQLite's 999-argument limit on API 30. */
internal const val MAX_SQL_ARGS = 900

/** Swipe decks, swipe history and the move queue writes of a swipe (iOS `SwipeDeckStore`). */
@Dao
abstract class DeckDao {
    /**
     * Records one swipe decision in one transaction:
     * - upserts [fingerprint], so every key in a deck or in the move queue has a fingerprint row (`AssetKeyGuard`);
     * - with a [deckKey], replaces this deck's row and, for any decision but `Marked`, deletes the key's marks in
     *   every deck, so a keep always wins over an older mark (iOS `SwipeDeckEntry.swift:62-71`);
     * - with no [deckKey] (an unsaved session) writes no deck row and clears no mark, as iOS records nothing then
     *   (`SwipeSessionViewModel.swift:406-412`);
     * - `Album` queues a `pending_move` to [albumPath], unless the file is already there (PRD §2.6);
     * - `Keep` and `Skip` delete the key's queued or failed move, from any deck: the newest location choice wins;
     * - `Marked`, `Convert` and `KeepMotion` delete it only when it was filed from this deck (or, with no [deckKey],
     *   this session), whose `Album` entry they replace. A mark can still be undone, and a motion decision says
     *   nothing about where the file goes, so another deck's move stays.
     * It writes no `swipe_record`; use [upsertRecord].
     */
    @Transaction
    open suspend fun record(
        deckKey: String?,
        fingerprint: AssetFingerprint,
        decision: DeckDecision,
        albumPath: String?,
        fromRelativePath: String,
        sessionId: String,
        now: Long,
    ) {
        require(decision != DeckDecision.Album || albumPath != null) { "An Album decision needs albumPath" }
        val key = fingerprint.assetKey
        upsertFingerprint(fingerprint)
        if (deckKey != null) {
            deleteEntry(deckKey, key)
            if (decision != DeckDecision.Marked) deleteMarks(key)
            insertEntry(SwipeDeckEntry(deckKey, key, decision, now))
        }
        if (decision == DeckDecision.Album && !albumPath.equals(fromRelativePath, ignoreCase = true)) {
            upsertMove(PendingMove(key, deckKey, sessionId, fromRelativePath, albumPath!!, MoveState.Queued, now, null))
        } else if (decision == DeckDecision.Album || decision == DeckDecision.Keep || decision == DeckDecision.Skip) {
            deleteUnappliedMove(key)
        } else {
            deleteUnappliedMoveFiledFrom(key, deckKey, sessionId)
        }
    }

    /** Removes the keys from every deck and from the move queue: they left the library. */
    @Transaction
    open suspend fun removeEverywhere(keys: Collection<String>) {
        keys.chunked(MAX_SQL_ARGS).forEach {
            deleteEntriesEverywhere(it)
            deleteMoves(it)
        }
    }

    /** Removes this deck's decisions for the keys (undo, unmark). */
    @Transaction
    open suspend fun remove(keys: Collection<String>, deckKey: String) {
        keys.chunked(MAX_SQL_ARGS).forEach { deleteEntriesInDeck(it, deckKey) }
    }

    /** "Keep All Items" removes `Marked`; "Start Over" removes `Keep`, `Skip` and `Album`. */
    @Query("DELETE FROM swipe_deck_entry WHERE deckKey = :deckKey AND decision IN (:kinds)")
    abstract suspend fun removeKinds(kinds: Collection<DeckDecision>, deckKey: String)

    @Query("SELECT assetKey FROM swipe_deck_entry WHERE deckKey = :deckKey AND decision = 'Marked'")
    abstract suspend fun markedKeys(deckKey: String): List<String>

    /** Every mark in every deck; drives the "N marked" home cards. */
    @Query("SELECT * FROM swipe_deck_entry WHERE decision = 'Marked'")
    abstract fun allMarked(): Flow<List<SwipeDeckEntry>>

    /** The deck's decisions, oldest first. */
    @Query("SELECT * FROM swipe_deck_entry WHERE deckKey = :deckKey ORDER BY decidedAt")
    abstract suspend fun decisions(deckKey: String): List<SwipeDeckEntry>

    @Upsert
    abstract suspend fun upsertRecord(record: SwipeRecord)

    @Transaction
    open suspend fun deleteRecords(keys: Collection<String>) {
        keys.chunked(MAX_SQL_ARGS).forEach { deleteRecordChunk(it) }
    }

    /** Keys with swipe history; "Not Swiped Yet" leaves them out. */
    @Query("SELECT assetKey FROM swipe_record")
    abstract suspend fun swipedKeys(): List<String>

    /** Reset Swipe Sessions: every swipe record and deck entry, marks included. Fingerprints and queued moves stay. */
    @Transaction
    open suspend fun clearHistory() {
        clearRecords()
        clearEntries()
    }

    @Query("DELETE FROM swipe_record")
    protected abstract suspend fun clearRecords()

    @Query("DELETE FROM swipe_deck_entry")
    protected abstract suspend fun clearEntries()

    /** The fingerprints [record] stored: a swipe commit sends a mark only while the file still matches (PRD §2.5). */
    @Transaction
    open suspend fun fingerprints(keys: Collection<String>): List<AssetFingerprint> =
        keys.chunked(MAX_SQL_ARGS).flatMap { fingerprintChunk(it) }

    @Query("SELECT * FROM asset_fingerprint WHERE assetKey IN (:keys)")
    protected abstract suspend fun fingerprintChunk(keys: List<String>): List<AssetFingerprint>

    @Query("DELETE FROM swipe_deck_entry WHERE deckKey = :deckKey AND assetKey = :key")
    protected abstract suspend fun deleteEntry(deckKey: String, key: String)

    @Query("DELETE FROM swipe_deck_entry WHERE assetKey = :key AND decision = 'Marked'")
    protected abstract suspend fun deleteMarks(key: String)

    @Insert
    protected abstract suspend fun insertEntry(entry: SwipeDeckEntry)

    @Upsert
    protected abstract suspend fun upsertMove(move: PendingMove)

    @Upsert
    protected abstract suspend fun upsertFingerprint(fingerprint: AssetFingerprint)

    @Query("DELETE FROM pending_move WHERE assetKey = :key AND state IN ('Queued', 'Failed')")
    protected abstract suspend fun deleteUnappliedMove(key: String)

    @Query(
        "DELETE FROM pending_move WHERE assetKey = :key AND state IN ('Queued', 'Failed') AND deckKey IS :deckKey " +
            "AND (:deckKey IS NOT NULL OR sessionId = :sessionId)",
    )
    protected abstract suspend fun deleteUnappliedMoveFiledFrom(key: String, deckKey: String?, sessionId: String)

    @Query("DELETE FROM swipe_deck_entry WHERE assetKey IN (:keys)")
    protected abstract suspend fun deleteEntriesEverywhere(keys: List<String>)

    @Query("DELETE FROM swipe_deck_entry WHERE deckKey = :deckKey AND assetKey IN (:keys)")
    protected abstract suspend fun deleteEntriesInDeck(keys: List<String>, deckKey: String)

    @Query("DELETE FROM pending_move WHERE assetKey IN (:keys)")
    protected abstract suspend fun deleteMoves(keys: List<String>)

    @Query("DELETE FROM swipe_record WHERE assetKey IN (:keys)")
    protected abstract suspend fun deleteRecordChunk(keys: List<String>)
}
