package com.sakshammittal.tidybyte.core.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

/** Room v1. Excluded from backup and device transfer: stored keys must never land on another library. */
@Database(
    entities = [
        SwipeRecord::class,
        SwipeDeckEntry::class,
        PendingMove::class,
        AssetFingerprint::class,
        CompressionRecord::class,
        StorageSnapshot::class,
        CleanupActivityRecord::class,
    ],
    version = 1,
    exportSchema = true,
)
abstract class TidyDatabase : RoomDatabase() {
    abstract fun deck(): DeckDao

    abstract fun moves(): MoveDao

    abstract fun fingerprints(): FingerprintDao

    abstract fun ledger(): LedgerDao

    abstract fun storage(): StorageDao

    abstract fun compression(): CompressionDao

    companion object {
        fun build(context: Context): TidyDatabase =
            Room.databaseBuilder(context, TidyDatabase::class.java, "tidybyte.db").build()

        fun buildInMemory(context: Context): TidyDatabase =
            Room.inMemoryDatabaseBuilder(context, TidyDatabase::class.java).build()
    }
}
