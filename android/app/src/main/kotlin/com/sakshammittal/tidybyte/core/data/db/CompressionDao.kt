package com.sakshammittal.tidybyte.core.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

/** The compression journal and history. Reconcile resolves `Pending` rows at start (SAFE-11). */
@Dao
interface CompressionDao {
    /** Returns the new row id. */
    @Insert
    suspend fun insert(record: CompressionRecord): Long

    @Update
    suspend fun update(record: CompressionRecord)

    @Query("SELECT * FROM compression_record WHERE id = :id")
    suspend fun get(id: Long): CompressionRecord?

    @Query("SELECT * FROM compression_record WHERE outcome = 'Pending' ORDER BY compressedAt")
    suspend fun pending(): List<CompressionRecord>

    /** Newest first. */
    @Query("SELECT * FROM compression_record ORDER BY compressedAt DESC")
    fun history(): Flow<List<CompressionRecord>>

    /** The rows the ledger summary folds in. */
    @Query("SELECT * FROM compression_record WHERE outcome = 'Completed'")
    fun completed(): Flow<List<CompressionRecord>>
}
