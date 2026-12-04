package com.sakshammittal.tidybyte.core.data.smoke

import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.RoomDatabase

// shortcut: proves Room + KSP build only; the contracts work replaces it with TidyDatabase.
@Entity(tableName = "smoke")
data class SmokeEntity(@PrimaryKey val id: Long, val label: String)

@Dao
interface SmokeDao {
    @Insert
    suspend fun insert(entity: SmokeEntity)

    @Query("SELECT * FROM smoke WHERE id = :id")
    suspend fun get(id: Long): SmokeEntity?
}

@Database(entities = [SmokeEntity::class], version = 1, exportSchema = true)
abstract class SmokeDatabase : RoomDatabase() {
    abstract fun smokeDao(): SmokeDao
}
