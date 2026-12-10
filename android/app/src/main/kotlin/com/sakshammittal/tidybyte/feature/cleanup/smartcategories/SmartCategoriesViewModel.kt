package com.sakshammittal.tidybyte.feature.cleanup.smartcategories

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import com.sakshammittal.tidybyte.core.analysis.ml.PhotoCategory
import com.sakshammittal.tidybyte.core.analysis.quality.KeywordQuery
import com.sakshammittal.tidybyte.core.analysis.quality.KeywordSearch
import com.sakshammittal.tidybyte.core.data.api.ScanRepository
import com.sakshammittal.tidybyte.core.data.prefs.Preferences
import com.sakshammittal.tidybyte.core.media.api.AccessRepository
import com.sakshammittal.tidybyte.core.media.api.CategorySensitivity
import com.sakshammittal.tidybyte.core.media.api.CleanupTool
import com.sakshammittal.tidybyte.core.media.api.MediaAccess
import com.sakshammittal.tidybyte.core.media.api.MediaItem
import com.sakshammittal.tidybyte.core.media.api.MediaQueries
import com.sakshammittal.tidybyte.core.media.api.MediaRepository
import com.sakshammittal.tidybyte.core.media.delete.CleanupDeleteFlow
import com.sakshammittal.tidybyte.feature.cleanup.common.ItemSort
import com.sakshammittal.tidybyte.feature.cleanup.common.ScanListViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

/**
 * Smart Categories (PRD §3.2, iOS `SmartCategoriesViewModel`). The scan runs in `scans`, so it outlives the screen. The
 * result keeps the sensitivity it was scanned with; a different setting offers a rescan. One set of marks serves all
 * categories; Delete sends the marks in the open category or search only. The category, the search, the sort and the
 * marks live in [handle] (SAFE-13).
 */
class SmartCategoriesViewModel(
    private val handle: SavedStateHandle,
    scans: ScanRepository,
    media: MediaRepository,
    private val access: AccessRepository,
    deleteFlow: CleanupDeleteFlow,
    appScope: CoroutineScope,
    preferences: Preferences,
    private val scanner: SmartCategoriesScanner,
) : ScanListViewModel<SmartResult>(
    handle, scans, media, access, deleteFlow, TOOL, appScope, ItemSort.Newest, STAMP, SmartResult.serializer(),
    { result -> result.photos.map { it.item } },
) {
    private val photos: StateFlow<Map<String, CategorizedPhoto>> =
        saved.map { result -> result?.value?.photos.orEmpty().associateBy { it.item.key } }.eagerly(emptyMap())

    /** The setting; the next scan uses it. */
    val sensitivity: StateFlow<CategorySensitivity> =
        preferences.settings.map { it.smartCategorySensitivity }.eagerly(CategorySensitivity.Balanced)

    /** The sensitivity the result on screen was scanned with; null while there is none. */
    val scannedWith: StateFlow<CategorySensitivity?> = saved.map { it?.value?.sensitivity }.eagerly(null)

    /** Photos that could not be decoded (iOS `skippedAnalysisCount`). */
    val skipped: StateFlow<Int> = saved.map { it?.value?.skipped ?: 0 }.eagerly(0)

    /** The live photos in each category. A photo counts in each of its categories. */
    val counts: StateFlow<Map<PhotoCategory, Int>> = combine(items, photos) { items, photos ->
        items.orEmpty().flatMap { photos[it.key]?.categories.orEmpty() }.groupingBy { it }.eachCount()
    }.eagerly(emptyMap())

    /** The chips: the categories with photos, in iOS order. */
    val categories: StateFlow<List<PhotoCategory>> =
        counts.map { counts -> PhotoCategory.entries.filter { (counts[it] ?: 0) > 0 } }.eagerly(emptyList())

    /** The open category: the chosen one while it has photos, else the first with photos. */
    val category: StateFlow<PhotoCategory?> = combine(handle.getStateFlow<PhotoCategory?>(CATEGORY, null), categories) { chosen, list ->
        chosen?.takeIf { it in list } ?: list.firstOrNull()
    }.eagerly(null)

    /** The submitted search text; blank = no search. */
    val query: StateFlow<String> = handle.getStateFlow(QUERY, "")

    /** The label search over the stored labels, and its message; null when no search is on. Search needs no new analysis. */
    val search: StateFlow<KeywordSearch?> = combine(query, items, photos) { query, items, photos ->
        val text = query.trim()
        if (text.isEmpty()) return@combine null
        val vocabulary = items.orEmpty().flatMapTo(HashSet()) { photos[it.key]?.labels?.keys.orEmpty() }
        KeywordQuery.search(text, vocabulary)
    }.eagerly(null)

    override val visible: StateFlow<List<MediaItem>?> = combine(items, photos, category, search, sort) { items, photos, category, search, sort ->
        sorted(
            items?.filter { item ->
                val photo = photos[item.key] ?: return@filter false
                // iOS `recomputeFiltered`: a search shows analysed photos its query matches.
                if (search != null) photo.analyzed && search.query?.matches(photo.labels.keys) == true else category in photo.categories
            },
            sort,
        )
    }.eagerly(null)

    /** The Swipe deck key (PRD §2.1): null while a search is on, as iOS. */
    val deckKey: StateFlow<String?> = combine(search, category) { search, category ->
        if (search != null || category == null) null else "$DECK_PREFIX${category.rawValue}"
    }.eagerly(null)

    /** Saved from Apps is open and holds a fifth of the photos or more: say it is a file name guess (iOS D-06). */
    val savedFromAppsIsAGuess: StateFlow<Boolean> = combine(category, search, counts, saved) { category, search, counts, saved ->
        val count = counts[PhotoCategory.SavedFromApps] ?: 0
        search == null && category == PhotoCategory.SavedFromApps && count > 0 && count * 5 >= maxOf(saved?.value?.total ?: 0, 1)
    }.eagerly(false)

    fun setCategory(value: PhotoCategory) {
        handle[CATEGORY] = value
    }

    /** Search or Clear: [text] blank ends the search. */
    fun search(text: String) {
        handle[QUERY] = text.trim()
    }

    /** Start Scan, Scan Again and Try Again. */
    override fun reload() = scan()

    /** A new scan clears the search and opens the first category with photos (iOS `scan`). */
    fun scan() {
        handle[QUERY] = ""
        handle[CATEGORY] = null
        val sensitivity = sensitivity.value
        val media = media
        val scanner = scanner
        val access = access
        scans.start(TOOL, STAMP, SmartResult.serializer(), SmartCheckpoint.serializer()) {
            val epoch = media.epoch.value
            val fullBeforeQuery = access.state.value.media == MediaAccess.Full
            val items = media.query(MediaQueries.photos)
            val warmEpoch = epoch.takeIf { fullBeforeQuery && access.state.value.media == MediaAccess.Full && it == media.epoch.value }
            scanner.scan(this, sensitivity, items, fullAccessEpoch = warmEpoch).also { recordCount(it.photos.size) }
        }
    }

    /** Stops the scan; its checkpoint stays, so the next scan of the same library and sensitivity resumes. */
    fun cancel() = scans.cancel(TOOL)

    private fun <T> Flow<T>.eagerly(initial: T) = stateIn(viewModelScope, SharingStarted.Eagerly, initial)

    companion object {
        val TOOL = CleanupTool.SmartCategories

        /** The deck key is this plus the iOS raw value of the open category. */
        const val DECK_PREFIX = "smartCategory."

        /** One result per tool: the sensitivity is inside the result, so a changed setting can offer a rescan. */
        const val STAMP = "v1"
        val SORTS = listOf(ItemSort.Newest, ItemSort.Oldest, ItemSort.Largest)
        private const val CATEGORY = "smart.category"
        private const val QUERY = "smart.query"
    }
}
