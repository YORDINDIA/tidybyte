package com.sakshammittal.tidybyte.fakes

import com.sakshammittal.tidybyte.core.data.db.StorageDao
import com.sakshammittal.tidybyte.core.data.db.StorageSnapshot
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map

/** In-memory [StorageDao]: one row per day, as the Room table keeps it. */
class FakeStorageDao(initial: List<StorageSnapshot> = emptyList()) : StorageDao {
    val rows = MutableStateFlow(initial)

    override suspend fun upsert(snapshot: StorageSnapshot) {
        rows.value = rows.value.filterNot { it.day == snapshot.day } + snapshot
    }

    override fun since(fromDay: Long): Flow<List<StorageSnapshot>> =
        rows.map { list -> list.filter { it.day >= fromDay }.sortedBy { it.day } }

    override suspend fun pruneBefore(day: Long) {
        rows.value = rows.value.filter { it.day >= day }
    }

    override suspend fun exists(day: Long): Boolean = rows.value.any { it.day == day }
}
