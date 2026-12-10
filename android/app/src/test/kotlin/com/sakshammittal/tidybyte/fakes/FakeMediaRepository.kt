package com.sakshammittal.tidybyte.fakes

import com.sakshammittal.tidybyte.core.media.api.AccessState
import com.sakshammittal.tidybyte.core.media.api.Album
import com.sakshammittal.tidybyte.core.media.api.LibraryChange
import com.sakshammittal.tidybyte.core.media.api.MediaItem
import com.sakshammittal.tidybyte.core.media.api.MediaQuery
import com.sakshammittal.tidybyte.core.media.api.MediaRepository
import com.sakshammittal.tidybyte.core.media.api.MediaSort
import com.sakshammittal.tidybyte.core.media.api.TrashedItem
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow

/** An in-memory library. [query] uses `MediaQuery.matches` and the sort comparator, like the contract says. */
class FakeMediaRepository(
    var library: List<MediaItem> = emptyList(),
    override val accessState: StateFlow<AccessState>? = null,
) : MediaRepository {
    var queryCalls = 0
        private set
    val itemReads = mutableListOf<Set<String>>()
    private val epochFlow = MutableStateFlow(0)
    private val changeFlow = MutableSharedFlow<LibraryChange>(replay = 1)
    var syncCalls = 0
        private set

    override val epoch: StateFlow<Int> = epochFlow.asStateFlow()
    override val changes: SharedFlow<LibraryChange> = changeFlow.asSharedFlow()

    /** The trash rows a test sets. */
    var trashed: List<TrashedItem> = emptyList()

    override suspend fun query(query: MediaQuery): List<MediaItem> {
        queryCalls++
        return library.filter(query::matches).sortedWith(query.sort.comparator)
    }

    override suspend fun trashed(): List<TrashedItem> = trashed

    var reconciliationUnavailable = false

    override suspend fun itemsForReconciliation(keys: Collection<String>): Map<String, MediaItem>? =
        if (reconciliationUnavailable) null else items(keys)

    override suspend fun items(keys: Collection<String>): Map<String, MediaItem> {
        val wanted = keys.toSet()
        itemReads += wanted
        return library.filter { it.key in wanted }.associateBy { it.key }
    }

    override suspend fun count() = library.size

    override suspend fun albums() = library.groupBy { it.relativePath }.map { (path, items) ->
        Album(path, path.trimEnd('/').substringAfterLast('/'), items.size, items.sortedWith(MediaSort.NewestFirst.comparator).first().key)
    }

    override suspend fun sync() {
        syncCalls++
    }

    /** Removes [removedKeys] from the library and emits one change with a new epoch. */
    suspend fun emitChange(removedKeys: Set<String> = emptySet(), changedKeys: Set<String> = emptySet(), versionChanged: Boolean = false) {
        library = library.filterNot { it.key in removedKeys }
        epochFlow.value++
        changeFlow.emit(LibraryChange(epochFlow.value, removedKeys, changedKeys, versionChanged))
    }
}
