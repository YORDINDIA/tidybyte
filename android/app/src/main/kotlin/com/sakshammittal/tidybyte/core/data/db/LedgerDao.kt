package com.sakshammittal.tidybyte.core.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

/** The append-only `cleanup_activity` ledger. There is no update or delete. */
@Dao
interface LedgerDao {
    @Insert
    suspend fun insert(record: CleanupActivityRecord)

    @Query("SELECT * FROM cleanup_activity ORDER BY recordedAt")
    fun all(): Flow<List<CleanupActivityRecord>>
}
