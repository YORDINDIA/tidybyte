// shortcut: in-memory decisions, replaced by the AND-16 session in Wave 3
package com.sakshammittal.tidybyte.feature.swipe.session

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.sakshammittal.tidybyte.R
import com.sakshammittal.tidybyte.core.data.db.DeckDao
import com.sakshammittal.tidybyte.core.data.prefs.AppSettings
import com.sakshammittal.tidybyte.core.designsystem.component.EmptyState
import com.sakshammittal.tidybyte.core.designsystem.component.TidySnackbarHost
import com.sakshammittal.tidybyte.core.designsystem.theme.Spacing
import com.sakshammittal.tidybyte.core.media.api.MediaItem
import com.sakshammittal.tidybyte.core.media.api.MediaRepository
import com.sakshammittal.tidybyte.core.media.api.SwipeFilter
import com.sakshammittal.tidybyte.core.media.api.ThumbnailLoader
import com.sakshammittal.tidybyte.core.media.api.toQuery
import com.sakshammittal.tidybyte.feature.swipe.deck.DeckCard
import com.sakshammittal.tidybyte.feature.swipe.deck.SwipeCardDeck
import com.sakshammittal.tidybyte.feature.swipe.deck.reduceSwipeMotion
import kotlinx.coroutines.flow.Flow

/** The deck's items: the filter's query, less the swiped keys where the `SwipeFilter.toQuery` contract says so. */
suspend fun previewItems(filter: SwipeFilter, media: MediaRepository, deck: DeckDao): List<MediaItem> {
    val query = filter.toQuery() ?: return emptyList()
    val items = media.query(query)
    if (filter != SwipeFilter.NotSwipedYet && filter != SwipeFilter.LargestFirst) return items
    val swiped = deck.swipedKeys().toSet()
    return items.filterNot { it.key in swiped }
}

/**
 * A temporary session so the deck can be tried on real photos before AND-16. Decisions live in this screen's
 * memory only: it never deletes, moves or writes anything, not even the zoom tip flag, so the tip shows once
 * per preview. [deck] is read for the swiped keys only.
 */
@Composable
fun DeckPreviewScreen(
    filter: SwipeFilter,
    media: MediaRepository,
    deck: DeckDao,
    settings: Flow<AppSettings>,
    loader: ThumbnailLoader,
    onExit: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val items by produceState<List<MediaItem>?>(null, filter) { value = previewItems(filter, media, deck) }
    val prefs = settings.collectAsStateWithLifecycle(null).value
    DeckPreviewContent(filter, items, prefs, loader, onExit, modifier)
}

/** The preview without its data sources, for [DeckPreviewScreen] and the Studio previews. Null = still loading. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DeckPreviewContent(
    filter: SwipeFilter,
    items: List<MediaItem>?,
    prefs: AppSettings?,
    loader: ThumbnailLoader,
    onExit: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var position by rememberSaveable(filter) { mutableIntStateOf(0) }
    var hintShown by rememberSaveable { mutableStateOf(false) }
    val snackbar = remember { SnackbarHostState() }
    val context = LocalContext.current
    val list = items

    Scaffold(
        modifier,
        topBar = {
            TopAppBar(
                title = {
                    val text = if (list.isNullOrEmpty()) stringResource(R.string.swipe)
                    else stringResource(R.string.n_of_n, minOf(position + 1, list.size), list.size)
                    Text(text)
                },
                actions = { TextButton(onClick = onExit) { Text(stringResource(R.string.exit)) } },
            )
        },
    ) { padding ->
        Box(Modifier.padding(padding).fillMaxSize()) {
            when {
                filter == SwipeFilter.WorstShots -> Text(
                    stringResource(R.string.swipe_quality_scan_later),
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.align(Alignment.Center).padding(Spacing.xxl),
                )
                list == null || prefs == null -> CircularProgressIndicator(Modifier.align(Alignment.Center))
                position >= list.size -> EmptyState(
                    R.drawable.ic_check_circle,
                    stringResource(R.string.all_caught_up),
                    stringResource(R.string.no_more_photos_to_review_with_this_filter),
                    Modifier.fillMaxSize(),
                    action = if (position > 0) {
                        { TextButton(onClick = { position-- }) { Text(stringResource(R.string.undo)) } }
                    } else {
                        null
                    },
                )
                else -> SwipeCardDeck(
                    cards = list.subList(position, minOf(position + 3, list.size)).map { DeckCard(it) },
                    canUndo = position > 0,
                    onDecide = { _, _ -> position++ },
                    onUndo = { if (position > 0) position-- },
                    loader = loader,
                    snackbar = snackbar,
                    reduceMotion = reduceSwipeMotion(prefs.reduceSwipeMotion, context),
                    hapticsEnabled = prefs.hapticsEnabled,
                    showZoomHint = !prefs.hasSeenZoomHint && !hintShown,
                    onZoomHintShown = { hintShown = true },
                    modifier = Modifier.fillMaxSize(),
                    prefetch = list.subList(minOf(position + 3, list.size), minOf(position + 13, list.size)),
                )
            }
            // Top: at the bottom the toast would cover the action row.
            TidySnackbarHost(snackbar, Modifier.align(Alignment.TopCenter))
        }
    }
}
