package com.sakshammittal.tidybyte.feature.cleanup.home

import android.util.Log
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.sakshammittal.tidybyte.R
import com.sakshammittal.tidybyte.app.navigation.Route
import com.sakshammittal.tidybyte.core.data.api.ScanRepository
import com.sakshammittal.tidybyte.core.data.prefs.AppSettings
import com.sakshammittal.tidybyte.core.designsystem.component.LimitedAccessBanner
import com.sakshammittal.tidybyte.core.designsystem.iconRes
import com.sakshammittal.tidybyte.core.designsystem.theme.LocalTidyColors
import com.sakshammittal.tidybyte.core.designsystem.theme.Spacing
import com.sakshammittal.tidybyte.core.designsystem.theme.TidyTheme
import com.sakshammittal.tidybyte.core.designsystem.titleRes
import com.sakshammittal.tidybyte.core.media.api.CleanupTool
import com.sakshammittal.tidybyte.core.media.api.MediaItem
import com.sakshammittal.tidybyte.core.media.api.MediaQueries
import com.sakshammittal.tidybyte.core.media.api.MediaRepository
import com.sakshammittal.tidybyte.core.media.api.ToolCategory
import com.sakshammittal.tidybyte.core.platform.Formatters
import com.sakshammittal.tidybyte.core.work.snapshot.ReclaimBucketer
import com.sakshammittal.tidybyte.feature.cleanup.common.ThemePreviews
import com.sakshammittal.tidybyte.feature.cleanup.photocompression.PhotoCompressionPolicy
import java.text.NumberFormat
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.stateIn

/** A card's badge (iOS `CleanupHomeView.badgeView`). */
sealed interface Badge {
    data class Count(val count: Int) : Badge

    data object None : Badge

    /** No count yet: a scan tool that was not scanned since the last library change. */
    data object NotScanned : Badge
}

/** What the Cleanup home shows. [counts]: a tool that is absent is not scanned. */
data class CleanupHome(val counts: Map<CleanupTool, Int>, val reclaimBytes: Long, val reclaimItems: Int) {
    fun badge(tool: CleanupTool): Badge = when (val count = counts[tool]) {
        null -> Badge.NotScanned
        0 -> Badge.None
        else -> Badge.Count(count)
    }

    /** iOS `CleanupHomeView.swift:26`: the biggest pile in Free Up Space; none when that group has nothing to clean. */
    val startHere: CleanupTool? = CleanupTool.entries
        .filter { it.category == ToolCategory.FreeUpSpace && (counts[it] ?: 0) > 0 }
        .maxByOrNull { counts.getValue(it) }

    companion object {
        /**
         * The counts that one pass over [items] gives (iOS `CleanupLibraryRollup`), each with the rule of its tool's
         * list, and the "You Could Free" total from [ReclaimBucketer], as on the Storage tab and the widget. [chatEntries]
         * are the chat buckets or folders (`chatAlbumIDs`, or the PRD defaults).
         */
        fun of(
            items: List<MediaItem>,
            largeFileBytes: Long,
            scanned: Map<CleanupTool, Int>,
            chatEntries: Collection<String> = MediaQueries.DEFAULT_CHAT_BUCKETS,
        ): CleanupHome {
            val large = MediaQueries.largeFiles(largeFileBytes)
            val derived = mapOf(
                CleanupTool.Screenshots to items.count(MediaQueries.screenshots::matches),
                CleanupTool.ScreenRecordings to items.count(MediaQueries.screenRecordings::matches),
                CleanupTool.LargeFiles to items.count(large::matches),
                // The name rule, as iOS `rollup.livePhotos`: it also counts originals that already have a live copy and
                // files that the tool's parser rejects later.
                CleanupTool.MotionPhotos to items.count(MediaQueries::isMotionPhoto),
                // iOS `largeVideos`: the tool lists every video, but only the big ones count here.
                CleanupTool.VideoCompression to items.count { it.isVideo && it.sizeBytes > ReclaimBucketer.LARGE_VIDEO_BYTES },
                // The tool's default list (Show All off), as iOS `photoCompressionCandidates`.
                // shortcut: still counts the app's own copies and compressed originals that the tool hides, add the
                // CompressionRunner's keys if users see the badge run higher than the list.
                CleanupTool.PhotoCompression to PhotoCompressionPolicy.listed(items, emptySet()).count(PhotoCompressionPolicy::shrinks),
                CleanupTool.ChatMedia to items.count { MediaQueries.chatBucket(it, chatEntries) != null },
            )
            val buckets = ReclaimBucketer.buckets(items, largeFileBytes)
            // A count from the live library wins over a scan's, which is older (iOS `ScanResults.counts`).
            return CleanupHome(scanned + derived, buckets.sumOf { it.bytes }, buckets.sumOf { it.count })
        }
    }
}

/**
 * The Cleanup home (AND-22). One library query per library change, threshold change or chat-album change feeds the
 * query tools' badges and the hero. Scan tools show [ScanRepository.counts], which expire on a library change (Not
 * scanned). The Chat Media badge is counted here, not recorded by the tool (a count that outlives a folder change).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class CleanupHomeViewModel(media: MediaRepository, scans: ScanRepository, settings: Flow<AppSettings>) : ViewModel() {
    /**
     * The last library query and its epoch and settings. A return to the screen restarts the flow below (after
     * [SharingStarted.WhileSubscribed]'s 5 s), and with nothing changed it reuses these items instead of a new query.
     */
    private var last: Pair<Pair<Int, Pair<Long, Set<String>?>>, List<MediaItem>>? = null

    private val library = combine(media.epoch, settings.map { it.largeFileThresholdBytes to it.chatAlbumIDs }.distinctUntilChanged(), ::Pair)
        .mapLatest { key ->
            val (bytes, chat) = key.second
            try {
                val items = last?.takeIf { it.first == key }?.second ?: media.query(MediaQueries.all).also { last = key to it }
                Triple(items, bytes, chat)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // The last counts stay; the next library change tries again.
                Log.e(TAG, "Library query failed", e)
                null
            }
        }
        .filterNotNull()

    /** Null until the first query ends. */
    val home: StateFlow<CleanupHome?> = combine(library, scans.counts) { (items, bytes, chat), scanned ->
        CleanupHome.of(items, bytes, scanned, chat ?: MediaQueries.DEFAULT_CHAT_BUCKETS)
    }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    private companion object {
        const val TAG = "CleanupHome"
    }
}

/** AND-22. Each card calls [onOpen] with its `Route.Tool`. */
@Composable
fun CleanupHomeScreen(
    media: MediaRepository,
    scans: ScanRepository,
    settings: Flow<AppSettings>,
    onOpen: (Route.Tool) -> Unit,
    partialAccess: Boolean = false,
    onSelectMore: () -> Unit = {},
) {
    val model = viewModel { CleanupHomeViewModel(media, scans, settings) }
    val home by model.home.collectAsStateWithLifecycle()
    CleanupHomeContent(home, onOpen, partialAccess, onSelectMore)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CleanupHomeContent(home: CleanupHome?, onOpen: (Route.Tool) -> Unit, partialAccess: Boolean, onSelectMore: () -> Unit) {
    Scaffold(topBar = { TopAppBar(title = { Text(stringResource(R.string.cleanup)) }) }) { padding ->
        BoxWithConstraints(Modifier.padding(padding).fillMaxSize(), contentAlignment = Alignment.TopCenter) {
            // One column at large text sizes, as iOS does at accessibility sizes.
            val columns = if (LocalDensity.current.fontScale >= 1.5f) 1 else (maxWidth / 180.dp).toInt().coerceIn(1, 3)
            Column(
                Modifier
                    .widthIn(max = 920.dp)
                    .verticalScroll(rememberScrollState())
                    .padding(Spacing.lg),
                verticalArrangement = Arrangement.spacedBy(Spacing.xl),
            ) {
                // Limited access makes every tool look short of items, so it comes first (iOS `CleanupHomeView`).
                if (partialAccess) LimitedAccessBanner(onSelectMore)
                if (home != null && home.reclaimBytes > 0) ReclaimHero(home.reclaimBytes, home.reclaimItems)
                ToolCategory.entries.forEach { category -> ToolGroup(category, home, columns, onOpen) }
            }
        }
    }
}

/** iOS `ReclaimableHeroCard`: the app-wide total, one element for TalkBack. */
@Composable
private fun ReclaimHero(bytes: Long, items: Int) {
    val size = Formatters.fileSize(LocalContext.current, bytes)
    val itemCount = pluralStringResource(R.plurals.n_item, items, items)
    val label = stringResource(R.string.you_could_free_up_to_x_on_this_device_from_x, size, itemCount)
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
        modifier = Modifier.fillMaxWidth().clearAndSetSemantics { contentDescription = label },
    ) {
        Column(Modifier.padding(Spacing.xl), verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
            Text(
                stringResource(R.string.you_could_free),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(stringResource(R.string.up_to_x, size), style = MaterialTheme.typography.displaySmall, fontWeight = FontWeight.SemiBold)
            Text(
                stringResource(R.string.platform_on_this_device_from_x_screenshots_live_photos_large_videos_p, itemCount),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                stringResource(R.string.platform_live_photos_and_large_videos_count_at_about_half_their_size),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun ToolGroup(category: ToolCategory, home: CleanupHome?, columns: Int, onOpen: (Route.Tool) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(Spacing.md)) {
        Column(Modifier.semantics(mergeDescendants = true) { heading() }) {
            Text(stringResource(category.titleRes), style = MaterialTheme.typography.titleLarge)
            Text(
                stringResource(category.subtitleRes),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        CleanupTool.entries.filter { it.category == category }.chunked(columns).forEach { row ->
            // Cards in a row share one height, so their edges line up when one title wraps.
            Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(Spacing.md)) {
                row.forEach { tool ->
                    ToolCard(
                        tool,
                        home?.badge(tool),
                        startHere = tool == home?.startHere,
                        onClick = { onOpen(Route.Tool(tool)) },
                        modifier = Modifier.weight(1f).fillMaxHeight(),
                    )
                }
                repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

/** A tool card: the bare glyph, the badge, the name and the line under it, and Start here on the top tool. */
@Composable
private fun ToolCard(tool: CleanupTool, badge: Badge?, startHere: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Card(
        onClick = onClick,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        modifier = modifier,
    ) {
        Column(Modifier.fillMaxSize().padding(Spacing.lg), verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    painterResource(tool.iconRes),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(28.dp),
                )
                Spacer(Modifier.weight(1f))
                BadgeText(badge)
            }
            Text(stringResource(tool.titleRes), style = MaterialTheme.typography.titleMedium)
            Text(
                stringResource(tool.descriptionRes),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            // The whole card opens the tool, so no chevron row: only Start here earns a line at the bottom.
            if (startHere) {
                Spacer(Modifier.weight(1f))
                Text(
                    stringResource(R.string.start_here),
                    style = MaterialTheme.typography.labelLarge,
                    color = LocalTidyColors.current.actionText,
                )
            }
        }
    }
}

/** Plain text, not a pill: the count in the primary ink, None and Not scanned quieter. Nothing while loading. */
@Composable
private fun BadgeText(badge: Badge?) {
    when (badge) {
        null -> Unit
        is Badge.Count -> Text(
            NumberFormat.getIntegerInstance(LocalConfiguration.current.locales[0]).format(badge.count),
            style = MaterialTheme.typography.titleMedium,
        )
        Badge.None -> Quiet(stringResource(R.string.none))
        Badge.NotScanned -> Quiet(stringResource(R.string.not_scanned))
    }
}

/** Smaller than a count, so the cards with something to clean stand out from the rest. */
@Composable
private fun Quiet(text: String) =
    Text(text, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)

/** iOS `CleanupToolCategory.subtitle`. */
@get:StringRes
private val ToolCategory.subtitleRes: Int
    get() = when (this) {
        ToolCategory.FreeUpSpace -> R.string.delete_what_you_don_t_need
        ToolCategory.Organize -> R.string.decide_what_s_worth_keeping
        ToolCategory.Shrink -> R.string.keep_everything_use_less_room
    }

/** iOS `CleanupTool.description`. */
@get:StringRes
private val CleanupTool.descriptionRes: Int
    get() = when (this) {
        CleanupTool.Duplicates -> R.string.find_exact_visual_duplicates
        CleanupTool.Similar -> R.string.photos_taken_close_together
        CleanupTool.Screenshots -> R.string.review_clean_up_screenshots
        CleanupTool.TextPhotos -> R.string.old_notes_tickets_and_receipts
        CleanupTool.ScreenRecordings -> R.string.review_recorded_videos
        CleanupTool.ChatMedia -> R.string.review_media_in_chat_albums
        CleanupTool.Blurry -> R.string.out_of_focus_poorly_lit
        CleanupTool.SmartCategories -> R.string.sort_photos_by_content_type
        CleanupTool.LargeFiles -> R.string.biggest_files_in_your_library
        CleanupTool.Bursts -> R.string.clean_up_burst_sequences
        CleanupTool.MotionPhotos -> R.string.convert_to_stills_save_space
        CleanupTool.VideoCompression -> R.string.compress_videos_to_save_space
        CleanupTool.PhotoCompression -> R.string.re_encode_photos_to_save_space
    }

@ThemePreviews
@Composable
private fun CleanupHomePreview() = TidyTheme {
    val counts = mapOf(
        CleanupTool.Screenshots to 214, CleanupTool.ScreenRecordings to 6, CleanupTool.LargeFiles to 38,
        CleanupTool.Duplicates to 0, CleanupTool.MotionPhotos to 120, CleanupTool.VideoCompression to 4,
    )
    CleanupHomeContent(CleanupHome(counts, 3_400_000_000, 412), onOpen = {}, partialAccess = false, onSelectMore = {})
}
