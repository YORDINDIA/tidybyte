package com.sakshammittal.tidybyte.core.data.db

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert

/** Fingerprints of stored keys, and the key re-map after a MediaStore rebuild (PENDING SP4). */
@Dao
abstract class FingerprintDao {
    @Upsert
    abstract suspend fun upsert(fingerprints: List<AssetFingerprint>)

    @Transaction
    open suspend fun get(keys: Collection<String>): List<AssetFingerprint> = keys.chunked(MAX_SQL_ARGS).flatMap { getChunk(it) }

    @Query("SELECT * FROM asset_fingerprint")
    abstract suspend fun all(): List<AssetFingerprint>

    @Transaction
    open suspend fun delete(keys: Collection<String>) {
        keys.chunked(MAX_SQL_ARGS).forEach { deleteChunk(it) }
    }

    /**
     * Re-keys every key column in one transaction. [changes] maps old keys to new keys and must be one-to-one;
     * a swap (A to B, B to A) is fine. [dropped] keys leave every table, but compression history keeps them as
     * `dropped:<key>`, so a reused `_ID` never matches them. Throws, and changes nothing, when a new key collides
     * with a key that stays.
     */
    @Transaction
    open suspend fun remap(changes: Map<String, String>, dropped: Collection<String>) {
        dropped.chunked(MAX_SQL_ARGS).forEach {
            deleteChunk(it)
            deleteRecords(it)
            deleteEntries(it)
            deleteMoves(it)
        }
        dropped.forEach { rekey(it, "dropped:$it") }
        // Two phases, so a new key that equals another row's old key never collides mid-way.
        val moved = changes.filter { (old, new) -> old != new }
        moved.forEach { (old, new) -> rekey(old, "remap:$new") }
        moved.forEach { (_, new) -> rekey("remap:$new", new) }
    }

    private suspend fun rekey(from: String, to: String) {
        rekeyFingerprint(from, to)
        rekeyRecord(from, to)
        rekeyEntry(from, to)
        rekeyMove(from, to)
        rekeyOriginal(from, to)
        rekeyReplacement(from, to)
    }

    @Query("SELECT * FROM asset_fingerprint WHERE assetKey IN (:keys)")
    protected abstract suspend fun getChunk(keys: List<String>): List<AssetFingerprint>

    @Query("DELETE FROM asset_fingerprint WHERE assetKey IN (:keys)")
    protected abstract suspend fun deleteChunk(keys: List<String>)

    @Query("DELETE FROM swipe_record WHERE assetKey IN (:keys)")
    protected abstract suspend fun deleteRecords(keys: List<String>)

    @Query("DELETE FROM swipe_deck_entry WHERE assetKey IN (:keys)")
    protected abstract suspend fun deleteEntries(keys: List<String>)

    @Query("DELETE FROM pending_move WHERE assetKey IN (:keys)")
    protected abstract suspend fun deleteMoves(keys: List<String>)

    @Query("UPDATE asset_fingerprint SET assetKey = :to WHERE assetKey = :from")
    protected abstract suspend fun rekeyFingerprint(from: String, to: String)

    @Query("UPDATE swipe_record SET assetKey = :to WHERE assetKey = :from")
    protected abstract suspend fun rekeyRecord(from: String, to: String)

    @Query("UPDATE swipe_deck_entry SET assetKey = :to WHERE assetKey = :from")
    protected abstract suspend fun rekeyEntry(from: String, to: String)

    @Query("UPDATE pending_move SET assetKey = :to WHERE assetKey = :from")
    protected abstract suspend fun rekeyMove(from: String, to: String)

    @Query("UPDATE compression_record SET originalKey = :to WHERE originalKey = :from")
    protected abstract suspend fun rekeyOriginal(from: String, to: String)

    @Query("UPDATE compression_record SET replacementKey = :to WHERE replacementKey = :from")
    protected abstract suspend fun rekeyReplacement(from: String, to: String)
}
