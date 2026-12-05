package com.sakshammittal.tidybyte.core.data.db

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

/** Daily storage snapshots: one per local day, pruned after 60 days. */
@Dao
interface StorageDao {
    @Upsert
    suspend fun upsert(snapshot: StorageSnapshot)

    @Query("SELECT * FROM storage_snapshot WHERE day >= :fromDay ORDER BY day")
    fun since(fromDay: Long): Flow<List<StorageSnapshot>>

    @Query("DELETE FROM storage_snapshot WHERE day < :day")
    suspend fun pruneBefore(day: Long)

    @Query("SELECT EXISTS(SELECT 1 FROM storage_snapshot WHERE day = :day)")
    suspend fun exists(day: Long): Boolean
}
