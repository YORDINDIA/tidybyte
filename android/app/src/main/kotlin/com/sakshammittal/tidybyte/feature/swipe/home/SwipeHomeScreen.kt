package com.sakshammittal.tidybyte.feature.swipe.home

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.sakshammittal.tidybyte.R
import com.sakshammittal.tidybyte.core.data.db.DeckDao
import com.sakshammittal.tidybyte.core.data.db.SwipeDeckEntry
import com.sakshammittal.tidybyte.core.data.prefs.AppSettings
import com.sakshammittal.tidybyte.core.designsystem.component.Chevron
import com.sakshammittal.tidybyte.core.designsystem.component.LibraryHeader
import com.sakshammittal.tidybyte.core.designsystem.component.LibraryReadError
import com.sakshammittal.tidybyte.core.designsystem.component.Panel
import com.sakshammittal.tidybyte.core.designsystem.component.PhotoStack
import com.sakshammittal.tidybyte.core.designsystem.component.ReviewProgress
import com.sakshammittal.tidybyte.core.designsystem.component.RowDivider
import com.sakshammittal.tidybyte.core.designsystem.component.SectionTitle
import com.sakshammittal.tidybyte.core.designsystem.component.SummaryPanel
import com.sakshammittal.tidybyte.core.designsystem.component.TonalIcon
import com.sakshammittal.tidybyte.core.designsystem.component.canvasColor
import com.sakshammittal.tidybyte.core.designsystem.theme.Spacing
import com.sakshammittal.tidybyte.core.media.api.MediaRepository
import com.sakshammittal.tidybyte.core.media.api.SwipeFilter
import com.sakshammittal.tidybyte.core.media.api.ThumbnailLoader
import com.sakshammittal.tidybyte.core.media.api.deckKey
import java.text.NumberFormat
import java.time.LocalDate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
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
    onOpenGuide: (() -> Unit)? = null,
) {
    var attempt by remember(media, deck) { mutableIntStateOf(0) }
    val counts by produceState<Result<SwipeHomeCounts>?>(null, media, deck, attempt) {
        value = null
        combine(media.epoch, deck.allMarked()) { _, marks -> marks }
            .mapLatest { marks ->
                try {
                    Result.success(swipeHomeCounts(media, deck, marks))
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Result.failure(e)
                }
            }
            .catch { emit(Result.failure(it)) }
            .collect { value = it }
    }
    val default = settings.collectAsStateWithLifecycle(null).value?.defaultSwipeFilter ?: SwipeFilter.NotSwipedYet
    var showDates by rememberSaveable { mutableStateOf(false) }
    var showAlbums by rememberSaveable { mutableStateOf(false) }
    SwipeHomeContent(
        counts = counts?.getOrNull(), default = default, onStart = onStart,
        onPickDate = { showDates = true }, onPickAlbum = { showAlbums = true },
        modifier = modifier, banners = banners, snackbar = snackbar, onOpenGuide = onOpenGuide,
        retryCounts = if (counts?.isFailure == true) ({ attempt++ }) else null,
    )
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
    onOpenGuide: (() -> Unit)? = null,
    retryCounts: (() -> Unit)? = null,
) {
    Scaffold(
        modifier,
        containerColor = canvasColor,
        topBar = {
            LibraryHeader(R.string.swipe) {
                if (onOpenGuide != null) {
                    IconButton(onClick = onOpenGuide) {
                        TonalIcon(R.drawable.ic_gesture, description = stringResource(R.string.swipe_guide))
                    }
                }
            }
        },
        snackbarHost = { snackbar?.let { SnackbarHost(it) } },
    ) { padding ->
        Box(Modifier.padding(padding).fillMaxSize().verticalScroll(rememberScrollState()), contentAlignment = Alignment.TopCenter) {
            Column(
                Modifier.widthIn(max = 640.dp).fillMaxWidth().padding(bottom = Spacing.xxl),
                verticalArrangement = Arrangement.spacedBy(Spacing.lg),
            ) {
                banners()
                if (retryCounts != null) {
                    Box(Modifier.padding(horizontal = Spacing.lg)) { LibraryReadError(retryCounts) }
                } else {
                    Hero(counts, default, onStart = { onStart(default) })
                }
                SectionTitle(stringResource(R.string.swipe_review_by), Modifier.padding(start = Spacing.xl, top = Spacing.xs))
                Panel(Modifier.padding(horizontal = Spacing.lg)) {
                    val c = counts
                    FilterCard(R.drawable.ic_auto_awesome, R.string.not_swiped_yet, R.string.photos_you_haven_t_reviewed_yet, first = true, marked = c?.marked(SwipeFilter.NotSwipedYet)) { onStart(SwipeFilter.NotSwipedYet) }
                    FilterCard(R.drawable.ic_blur_on, R.string.worst_shots, R.string.review_low_scoring_photos_lowest_first, scansLibrary = true, marked = c?.marked(SwipeFilter.WorstShots)) { onStart(SwipeFilter.WorstShots) }
                    FilterCard(R.drawable.ic_swap_vert, R.string.largest_first, R.string.biggest_photos_and_videos_first, scansLibrary = true, marked = c?.marked(SwipeFilter.LargestFirst)) { onStart(SwipeFilter.LargestFirst) }
                    FilterCard(R.drawable.ic_photo_library, R.string.all_media, R.string.every_photo_and_video_including_ones_you_skipped, count = c?.total?.takeIf { it > 0 }, marked = c?.marked(SwipeFilter.AllMedia)) { onStart(SwipeFilter.AllMedia) }
                    FilterCard(R.drawable.ic_calendar_month, R.string.photos_before_a_date, R.string.review_photos_and_videos_taken_on_or_before_a_date, marked = c?.marked("allMediaBefore."), onClick = onPickDate)
                    FilterCard(R.drawable.ic_folder_off, R.string.platform_not_in_any_user_album, R.string.photos_not_organized_into_your_albums, marked = c?.marked(SwipeFilter.NotInAnyAlbum)) { onStart(SwipeFilter.NotInAnyAlbum) }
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
    SummaryPanel(Modifier.padding(horizontal = Spacing.lg)) {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val photoWidth = (maxWidth * 0.38f).coerceAtMost(152.dp)
            val showPhotos = maxWidth >= 264.dp && LocalDensity.current.fontScale < 1.4f
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                    Text(
                        stringResource(R.string.swipe_to_organize),
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.Bold,
                    )
                    if (counts != null && counts.total > 0) {
                        Text(
                            stringResource(R.string.n_of_n_reviewed, counts.reviewed, counts.total),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        ReviewProgress(counts.reviewed, counts.total)
                    } else {
                        Text(
                            stringResource(R.string.choose_a_filter_to_start_reviewing_your_photos),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                if (showPhotos) PhotoStack(width = photoWidth)
            }
        }
        Button(
            onClick = onStart,
            modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
            contentPadding = ButtonDefaults.ButtonWithIconContentPadding,
        ) {
            Icon(painterResource(R.drawable.ic_play_arrow_fill1), null, Modifier.size(22.dp))
            Text(
                stringResource(R.string.start_with_x, stringResource(default.titleRes())),
                Modifier.padding(start = ButtonDefaults.IconSpacing),
                style = MaterialTheme.typography.titleSmall,
                textAlign = TextAlign.Center,
            )
        }
    }
}

@Composable
private fun FilterCard(
    @DrawableRes icon: Int,
    @StringRes title: Int,
    @StringRes description: Int,
    first: Boolean = false,
    scansLibrary: Boolean = false,
    count: Int? = null,
    marked: Int? = null,
    onClick: () -> Unit,
) {
    if (!first) RowDivider(start = 68.dp)
    Row(
        Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = Spacing.lg, vertical = 14.dp),
        horizontalArrangement = Arrangement.spacedBy(Spacing.md),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val tint = when (icon) {
            R.drawable.ic_blur_on, R.drawable.ic_calendar_month -> MaterialTheme.colorScheme.tertiary
            R.drawable.ic_swap_vert, R.drawable.ic_folder_off -> MaterialTheme.colorScheme.secondary
            else -> MaterialTheme.colorScheme.primary
        }
        TonalIcon(icon, tint)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
            Text(stringResource(title), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            Text(stringResource(description), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (scansLibrary) {
                Text(
                    stringResource(R.string.scans_library),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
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
            Text(NumberFormat.getIntegerInstance(LocalConfiguration.current.locales[0]).format(count), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Chevron()
    }
}
