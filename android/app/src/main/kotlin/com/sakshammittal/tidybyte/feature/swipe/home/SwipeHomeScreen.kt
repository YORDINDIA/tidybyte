package com.sakshammittal.tidybyte.feature.swipe.home

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.sakshammittal.tidybyte.R
import com.sakshammittal.tidybyte.core.data.db.DeckDao
import com.sakshammittal.tidybyte.core.data.db.SwipeDeckEntry
import com.sakshammittal.tidybyte.core.data.prefs.AppSettings
import com.sakshammittal.tidybyte.core.designsystem.theme.Spacing
import com.sakshammittal.tidybyte.core.media.api.MediaRepository
import com.sakshammittal.tidybyte.core.media.api.SwipeFilter
import com.sakshammittal.tidybyte.core.media.api.ThumbnailLoader
import com.sakshammittal.tidybyte.core.media.api.deckKey
import java.time.LocalDate
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.mapLatest

/** Library and saved-deck numbers for the home. [marked] counts live marked photos per deck key. */
@Immutable
data class SwipeHomeCounts(val total: Int, val reviewed: Int, val marked: Map<String, Int>) {
    fun marked(filter: SwipeFilter) = filter.deckKey?.let { marked[it] } ?: 0

    fun marked(prefix: String) = marked.filterKeys { it.startsWith(prefix) }.values.sum()
}

/** Counts only keys still in the library, so a photo deleted elsewhere drops out (`SwipeHomeView.swift:350-359`). */
suspend fun swipeHomeCounts(media: MediaRepository, deck: DeckDao, marks: List<SwipeDeckEntry>): SwipeHomeCounts {
    val live = media.items(marks.map { it.assetKey }.toSet()).keys
    return SwipeHomeCounts(
        total = media.count(),
        reviewed = media.items(deck.swipedKeys()).size,
        marked = marks.filter { it.assetKey in live }.groupingBy { it.deckKey }.eachCount(),
    )
}

/**
 * The Swipe tab home (AND-14, iOS `SwipeHomeView.swift:105-182`): [banners], the hero, then one card per
 * filter. Every card calls [onStart] with its filter; the caller opens `Route.SwipeSession(filter,
 * filter.deckKey)`. Counts refresh on every library epoch and every change to the marks. Without media
 * access the root gate covers this screen, so it has no state of its own for that.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalCoroutinesApi::class)
@Composable
fun SwipeHomeScreen(
    media: MediaRepository,
    deck: DeckDao,
    settings: Flow<AppSettings>,
    loader: ThumbnailLoader,
    onStart: (SwipeFilter) -> Unit,
    modifier: Modifier = Modifier,
    banners: @Composable ColumnScope.() -> Unit = {},
    today: () -> LocalDate = LocalDate::now,
    snackbar: SnackbarHostState? = null,
) {
    val counts by produceState<SwipeHomeCounts?>(null, media, deck) {
        combine(media.epoch, deck.allMarked()) { _, marks -> marks }
            .mapLatest { swipeHomeCounts(media, deck, it) }
            .collect { value = it }
    }
    val default = settings.collectAsStateWithLifecycle(null).value?.defaultSwipeFilter ?: SwipeFilter.NotSwipedYet
    var showDates by rememberSaveable { mutableStateOf(false) }
    var showAlbums by rememberSaveable { mutableStateOf(false) }
    SwipeHomeContent(counts, default, onStart, onPickDate = { showDates = true }, onPickAlbum = { showAlbums = true }, modifier, banners, snackbar)
    if (showDates) {
        DateCutoffSheet(today(), onDismiss = { showDates = false }, onStart = { day ->
            showDates = false
            onStart(SwipeFilter.AllMediaBefore(day.toEpochDay()))
        })
    }
    if (showAlbums) {
        AlbumPickerSheet(media, loader, onDismiss = { showAlbums = false }, onPick = { path ->
            showAlbums = false
            onStart(SwipeFilter.Album(path))
        })
    }
}

/** The stateless home, for [SwipeHomeScreen] and the previews. Null [counts] = still counting. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SwipeHomeContent(
    counts: SwipeHomeCounts?,
    default: SwipeFilter,
    onStart: (SwipeFilter) -> Unit,
    onPickDate: () -> Unit,
    onPickAlbum: () -> Unit,
    modifier: Modifier = Modifier,
    banners: @Composable ColumnScope.() -> Unit = {},
    snackbar: SnackbarHostState? = null,
) {
    val title = stringResource(R.string.swipe)
    Scaffold(
        modifier,
        topBar = { TopAppBar(title = { Text(title) }) },
        snackbarHost = { snackbar?.let { SnackbarHost(it) } },
    ) { padding ->
        Box(Modifier.padding(padding).fillMaxSize().verticalScroll(rememberScrollState()), contentAlignment = Alignment.TopCenter) {
            Column(
                Modifier.widthIn(max = 600.dp).fillMaxWidth().padding(bottom = Spacing.xxl),
                verticalArrangement = Arrangement.spacedBy(Spacing.xxl),
            ) {
                banners()
                Hero(counts, default, onStart = { onStart(default) })
                Column(Modifier.padding(horizontal = Spacing.lg), verticalArrangement = Arrangement.spacedBy(Spacing.md)) {
                    val c = counts
                    FilterCard(R.drawable.ic_auto_awesome, R.string.not_swiped_yet, R.string.photos_you_haven_t_reviewed_yet, isDefault = default == SwipeFilter.NotSwipedYet, marked = c?.marked(SwipeFilter.NotSwipedYet)) { onStart(SwipeFilter.NotSwipedYet) }
                    FilterCard(R.drawable.ic_blur_on, R.string.worst_shots, R.string.review_low_scoring_photos_lowest_first, scansLibrary = true, marked = c?.marked(SwipeFilter.WorstShots)) { onStart(SwipeFilter.WorstShots) }
                    FilterCard(R.drawable.ic_swap_vert, R.string.largest_first, R.string.biggest_photos_and_videos_first, scansLibrary = true, marked = c?.marked(SwipeFilter.LargestFirst)) { onStart(SwipeFilter.LargestFirst) }
                    FilterCard(R.drawable.ic_photo_library, R.string.all_media, R.string.every_photo_and_video_including_ones_you_skipped, isDefault = default == SwipeFilter.AllMedia, count = c?.total?.takeIf { it > 0 }, marked = c?.marked(SwipeFilter.AllMedia)) { onStart(SwipeFilter.AllMedia) }
                    FilterCard(R.drawable.ic_calendar_month, R.string.photos_before_a_date, R.string.review_photos_and_videos_taken_on_or_before_a_date, marked = c?.marked("allMediaBefore."), onClick = onPickDate)
                    FilterCard(R.drawable.ic_folder_off, R.string.platform_not_in_any_user_album, R.string.photos_not_organized_into_your_albums, isDefault = default == SwipeFilter.NotInAnyAlbum, marked = c?.marked(SwipeFilter.NotInAnyAlbum)) { onStart(SwipeFilter.NotInAnyAlbum) }
                    FilterCard(R.drawable.ic_folder, R.string.specific_album, R.string.review_photos_from_a_specific_album, marked = c?.marked("album."), onClick = onPickAlbum)
                }
            }
        }
    }
}

@StringRes
private fun SwipeFilter.titleRes() = when (this) {
    SwipeFilter.AllMedia -> R.string.all_media
    SwipeFilter.NotInAnyAlbum -> R.string.platform_not_in_any_user_album
    else -> R.string.not_swiped_yet
}

@Composable
private fun Hero(counts: SwipeHomeCounts?, default: SwipeFilter, onStart: () -> Unit) {
    Column(
        Modifier.fillMaxWidth().padding(top = Spacing.lg, start = Spacing.lg, end = Spacing.lg),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(Spacing.md),
    ) {
        StackMark()
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
            Text(stringResource(R.string.swipe_to_organize), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
            Text(
                stringResource(R.string.choose_a_filter_to_start_reviewing_your_photos),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            if (counts != null && counts.total > 0 && counts.reviewed > 0) {
                Text(
                    stringResource(R.string.n_of_n_reviewed, counts.reviewed, counts.total),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Button(onClick = onStart, contentPadding = ButtonDefaults.ButtonWithIconContentPadding) {
            Icon(painterResource(R.drawable.ic_play_arrow_fill1), null, Modifier.size(ButtonDefaults.IconSize))
            Text(stringResource(R.string.start_with_x, stringResource(default.titleRes())), Modifier.padding(start = ButtonDefaults.IconSpacing))
        }
    }
}

/** Three fanned cards, the iOS hero glyph (`SwipeHomeView.swift:195-215`). */
@Composable
private fun StackMark() {
    val color = MaterialTheme.colorScheme.primary
    Box(Modifier.size(72.dp, 60.dp).clearAndSetSemantics { }, contentAlignment = Alignment.Center) {
        listOf(Triple(-12f, (-8).dp, 0.3f), Triple(0f, 0.dp, 0.5f), Triple(12f, 8.dp, 0.8f)).forEach { (angle, dx, alpha) ->
            Box(
                Modifier
                    .offset(x = dx)
                    .rotate(angle)
                    .size(40.dp, 52.dp)
                    .background(color.copy(alpha = alpha), RoundedCornerShape(8.dp)),
            )
        }
    }
}

@Composable
private fun FilterCard(
    @DrawableRes icon: Int,
    @StringRes title: Int,
    @StringRes description: Int,
    isDefault: Boolean = false,
    scansLibrary: Boolean = false,
    count: Int? = null,
    marked: Int? = null,
    onClick: () -> Unit,
) {
    Card(onClick = onClick, modifier = Modifier.fillMaxWidth()) {
        Row(
            Modifier.padding(Spacing.lg),
            horizontalArrangement = Arrangement.spacedBy(Spacing.lg),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(painterResource(icon), null, Modifier.size(28.dp), tint = MaterialTheme.colorScheme.primary)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                Text(stringResource(title), style = MaterialTheme.typography.titleMedium)
                if (isDefault || scansLibrary) {
                    Text(
                        stringResource(if (isDefault) R.string.s_default else R.string.scans_library),
                        style = MaterialTheme.typography.labelMedium,
                        color = if (isDefault) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Text(stringResource(description), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (marked != null && marked > 0) {
                    Row(horizontalArrangement = Arrangement.spacedBy(Spacing.xs), verticalAlignment = Alignment.CenterVertically) {
                        Icon(painterResource(R.drawable.ic_delete_fill1), null, Modifier.size(14.dp))
                        // Kept for later: nothing is deleted until the user confirms.
                        Text(
                            pluralStringResource(R.plurals.n_item_marked_for_deletion, marked, marked),
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
            }
            if (count != null) {
                Text("$count", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Icon(painterResource(R.drawable.ic_chevron_right), null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.outline)
        }
    }
}
