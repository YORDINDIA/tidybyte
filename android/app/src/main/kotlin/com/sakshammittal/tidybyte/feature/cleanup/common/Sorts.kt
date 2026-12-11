package com.sakshammittal.tidybyte.feature.cleanup.common

import androidx.annotation.StringRes
import com.sakshammittal.tidybyte.R
import com.sakshammittal.tidybyte.core.media.api.MediaItem
import java.text.Collator
import java.util.Locale

/** The media filter of the item tools (iOS `MediaFilter`). */
enum class MediaFilter(@param:StringRes val label: Int) {
    All(R.string.all),
    Photos(R.string.photos),
    Videos(R.string.videos);

    fun apply(items: List<MediaItem>): List<MediaItem> = when (this) {
        All -> items
        Photos -> items.filterNot { it.isVideo }
        Videos -> items.filter { it.isVideo }
    }
}

/** The item order (iOS `MediaSortOrder`). Stable: ties keep their order. An unknown size (0) sorts last (SAFE-19). */
enum class ItemSort(@param:StringRes val label: Int) {
    Largest(R.string.largest),
    Newest(R.string.newest),
    Oldest(R.string.oldest),
    Filename(R.string.filename),
    Longest(R.string.longest);

    fun sort(items: List<MediaItem>, locale: Locale = Locale.getDefault()): List<MediaItem> = when (this) {
        Largest -> items.sortedByDescending { it.sizeBytes }
        Newest -> items.sortedByDescending { it.dateMs }
        Oldest -> items.sortedBy { it.dateMs }
        Filename -> {
            // Case-insensitive and locale-aware, as iOS `localizedCaseInsensitiveCompare`.
            val collator = Collator.getInstance(locale).apply { strength = Collator.SECONDARY }
            items.sortedWith { a, b -> collator.compare(a.displayName, b.displayName) }
        }
        // Photos have no duration: among them, and among equal lengths, the larger file comes first.
        Longest -> items.sortedWith(compareByDescending<MediaItem> { it.durationMs }.thenByDescending { it.sizeBytes })
    }

    companion object {
        /** Longest only when videos can be in the list. */
        fun options(includingVideos: Boolean): List<ItemSort> = if (includingVideos) entries else entries - Longest
    }
}

/** The group order (iOS `GroupSortOrder`): Largest = total size, Newest = latest item, Oldest = earliest item. Stable. */
enum class GroupSort(@param:StringRes val label: Int) {
    MostItems(R.string.most_items),
    Largest(R.string.largest),
    Newest(R.string.newest),
    Oldest(R.string.oldest);

    fun sort(groups: List<MediaGroup>): List<MediaGroup> = when (this) {
        MostItems -> groups.sortedByDescending { it.items.size }
        Largest -> groups.sortedByDescending { group -> group.items.sumOf { maxOf(0L, it.sizeBytes) } }
        Newest -> groups.sortedByDescending { group -> group.items.maxOfOrNull { it.dateMs } ?: Long.MIN_VALUE }
        Oldest -> groups.sortedBy { group -> group.items.minOfOrNull { it.dateMs } ?: Long.MAX_VALUE }
    }
}
