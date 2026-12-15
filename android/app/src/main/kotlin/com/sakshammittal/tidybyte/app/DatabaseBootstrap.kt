package com.sakshammittal.tidybyte.app

import android.content.Context
import com.sakshammittal.tidybyte.core.data.db.TidyDatabase

/** The database that backs durable cleanup state. */
sealed interface DatabaseState {
    data object Disk : DatabaseState
    data object Memory : DatabaseState
    data class Unavailable(val diskError: Throwable, val memoryError: Throwable) : DatabaseState

    val allowsDurableWrites: Boolean
        get() = this is Disk
}

/** Opens the real Room schema before repositories are created. */
internal class DatabaseBootstrap(
    context: Context,
    private val openDisk: () -> TidyDatabase = { TidyDatabase.build(context) },
    private val openMemory: () -> TidyDatabase = { TidyDatabase.buildInMemory(context) },
) {
    var database: TidyDatabase? = null
        private set

    private var ready: DatabaseState? = null

    // Once a repository has a DAO, retry must never close or replace the database under it.
    @Synchronized
    fun open(): DatabaseState {
        ready?.let { return it }
        val state = try {
            database = opened(openDisk)
            DatabaseState.Disk
        } catch (disk: Exception) {
            try {
                database = opened(openMemory)
                DatabaseState.Memory
            } catch (memory: Exception) {
                return DatabaseState.Unavailable(disk, memory)
            }
        }
        ready = state
        return state
    }

    private fun opened(factory: () -> TidyDatabase): TidyDatabase {
        val candidate = factory()
        try {
            // Room's builder is lazy. Open the file and validate its schema before exposing any DAOs.
            candidate.openHelper.writableDatabase
            return candidate
        } catch (error: Exception) {
            try {
                candidate.close()
            } catch (close: Exception) {
                error.addSuppressed(close)
            }
            throw error
        }
    }
}
