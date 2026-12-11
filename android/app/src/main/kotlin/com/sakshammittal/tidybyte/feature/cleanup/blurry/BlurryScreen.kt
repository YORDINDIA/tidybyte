package com.sakshammittal.tidybyte.feature.cleanup.blurry

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.sakshammittal.tidybyte.R
import com.sakshammittal.tidybyte.app.navigation.IdHandoff
import com.sakshammittal.tidybyte.app.navigation.Route
import com.sakshammittal.tidybyte.core.data.api.ScanRepository
import com.sakshammittal.tidybyte.core.data.prefs.Preferences
import com.sakshammittal.tidybyte.core.designsystem.iconRes
import com.sakshammittal.tidybyte.core.designsystem.theme.Spacing
import com.sakshammittal.tidybyte.core.designsystem.theme.TidyTheme
import com.sakshammittal.tidybyte.core.designsystem.titleRes
import com.sakshammittal.tidybyte.core.media.api.AccessRepository
import com.sakshammittal.tidybyte.core.media.api.BlurSensitivity
import com.sakshammittal.tidybyte.core.media.api.MediaItem
import com.sakshammittal.tidybyte.core.media.api.MediaRepository
import com.sakshammittal.tidybyte.core.media.api.SwipeFilter
import com.sakshammittal.tidybyte.core.media.api.ThumbnailLoader
import com.sakshammittal.tidybyte.core.media.delete.CleanupDeleteFlow
import com.sakshammittal.tidybyte.feature.cleanup.common.CleanupToolScreen
import com.sakshammittal.tidybyte.feature.cleanup.common.ItemGrid
import com.sakshammittal.tidybyte.feature.cleanup.common.ItemToolScreen
import com.sakshammittal.tidybyte.feature.cleanup.common.SortMenu
import com.sakshammittal.tidybyte.feature.cleanup.common.ThemePreviews
import com.sakshammittal.tidybyte.feature.cleanup.common.ToolPhase
import com.sakshammittal.tidybyte.feature.cleanup.common.rememberToolPhase
import com.sakshammittal.tidybyte.feature.cleanup.common.sizeText
import java.text.NumberFormat
import kotlinx.coroutines.CoroutineScope

/** The Swipe deck of [keys] under the `blurry` deck key (PRD §2.1). */
fun blurryDeck(handoff: IdHandoff, keys: List<String>) = Route.SwipeSession(SwipeFilter.Custom(handoff.put(keys)), BlurryViewModel.DECK)

/**
 * Blurry Photos (AND-25). The dependencies come from `AppContainer`; [appScope] runs the scan and the deletes.
 * [onReviewInSwipe] gets the open tab's photos as a [blurryDeck].
 */
@Composable
fun BlurryScreen(
    scans: ScanRepository,
    media: MediaRepository,
    access: AccessRepository,
    thumbnails: ThumbnailLoader,
    deleteFlow: CleanupDeleteFlow,
    appScope: CoroutineScope,
    preferences: Preferences,
    handoff: IdHandoff,
    onBack: () -> Unit,
    onReviewInSwipe: (Route.SwipeSession) -> Unit,
    partialAccess: Boolean = false,
    onSelectMore: () -> Unit = {},
) {
    val vm = viewModel {
        BlurryViewModel(createSavedStateHandle(), scans, media, access, deleteFlow, appScope, preferences, BlurryScanner.of(thumbnails))
    }
    BlurryScreen(vm, scans, thumbnails, onBack, { onReviewInSwipe(blurryDeck(handoff, it)) }, partialAccess, onSelectMore)
}

@Composable
internal fun BlurryScreen(
    vm: BlurryViewModel,
    scans: ScanRepository,
    thumbnails: ThumbnailLoader,
    onBack: () -> Unit,
    onReviewInSwipe: (keys: List<String>) -> Unit,
    partialAccess: Boolean = false,
    onSelectMore: () -> Unit = {},
) {
    val toolPhase = rememberToolPhase(scans, BlurryViewModel.TOOL, vm.resultCount)
    val newScan by vm.newScan.collectAsStateWithLifecycle()
    // "New Scan" shows the sensitivity again over the saved result.
    val phase = if (newScan && (toolPhase == ToolPhase.Results || toolPhase == ToolPhase.Empty)) ToolPhase.Idle else toolPhase
    val visible by vm.visible.collectAsStateWithLifecycle()
    val sort by vm.sort.collectAsStateWithLifecycle()
    val sensitivity by vm.sensitivity.collectAsStateWithLifecycle()
    val unreadable by vm.unreadable.collectAsStateWithLifecycle()
    val shown = visible.orEmpty()
    ItemToolScreen(
        model = vm,
        tool = BlurryViewModel.TOOL,
        explainer = stringResource(R.string.find_blurry_too_dark_and_overexposed_photos),
        emptyBody = stringResource(R.string.your_library_looks_clean),
        onBack = onBack,
        partialAccess = partialAccess,
        onSelectMore = onSelectMore,
        onReviewInSwipe = if (shown.isEmpty()) null else ({ onReviewInSwipe(shown.map { it.key }) }),
        phase = phase,
        onCancel = vm::cancel,
        skipped = unreadable,
        idleOptions = { SensitivityPicker(sensitivity, vm::setSensitivity) },
        actions = { if (phase == ToolPhase.Results) SortMenu(sort, BlurryViewModel.SORTS, { it.label }, vm::setSort) },
    ) { rows, _ -> BlurryResults(vm, rows, thumbnails) }
}

private val BlurSensitivity.label: Int
    get() = when (this) {
        BlurSensitivity.Low -> R.string.low
        BlurSensitivity.Medium -> R.string.medium
        BlurSensitivity.High -> R.string.high
    }

/** Low, Medium or High, written to the setting at once. */
@Composable
private fun SensitivityPicker(selected: BlurSensitivity, onSelect: (BlurSensitivity) -> Unit) {
    Column(Modifier.widthIn(max = 480.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
        Text(
            stringResource(R.string.blur_detection_sensitivity),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        val options = BlurSensitivity.entries
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            options.forEachIndexed { index, option ->
                SegmentedButton(
                    selected = option == selected,
                    onClick = { onSelect(option) },
                    shape = SegmentedButtonDefaults.itemShape(index, options.size),
                ) {
                    // One line: at a large font scale the label shrinks rather than break mid-word.
                    Text(stringResource(option.label), maxLines = 1, autoSize = TextAutoSize.StepBased(maxFontSize = LocalTextStyle.current.fontSize))
                }
            }
        }
    }
}

/** The tabs with their counts, then the open tab's grid, or All Clear when it has nothing. */
@Composable
private fun BlurryResults(vm: BlurryViewModel, rows: List<MediaItem>, thumbnails: ThumbnailLoader) {
    val tab by vm.tab.collectAsStateWithLifecycle()
    val counts by vm.counts.collectAsStateWithLifecycle()
    val selection by vm.selection.collectAsStateWithLifecycle()
    Column(Modifier.fillMaxSize()) {
        PrimaryTabRow(selectedTabIndex = tab.ordinal) {
            BlurryTab.entries.forEach { option ->
                Tab(
                    selected = option == tab,
                    onClick = { vm.setTab(option) },
                    text = { Text(stringResource(option.count, counts[option] ?: 0), maxLines = 2) },
                )
            }
        }
        if (rows.isEmpty()) {
            Column(
                Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(Spacing.lg),
                verticalArrangement = Arrangement.spacedBy(Spacing.md),
            ) {
                Notes(vm)
                Text(stringResource(R.string.all_clear), style = MaterialTheme.typography.titleMedium)
                Text(
                    stringResource(R.string.no_issues_found_in_this_category),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else {
            val label = stringResource(tab.score)
            ItemGrid(
                summary = pluralStringResource(R.plurals.n_photos_x, rows.size, rows.size, sizeText(rows)),
                items = rows,
                loader = thumbnails,
                selection = selection,
                onToggle = vm::toggle,
                onSelectAll = { vm.selectAll(rows) },
                onDeselectAll = { vm.deselectAll(rows) },
                onDelete = { vm.delete.request(listOf(it)) },
                modifier = Modifier.weight(1f),
                top = { Notes(vm) },
                detail = { ScoreBar(label, vm.score(it)) },
            )
        }
    }
}

/** The rescan offer when the setting changed since the scan, the skipped screenshots, and New Scan. */
@Composable
private fun Notes(vm: BlurryViewModel) {
    val scannedWith by vm.scannedWith.collectAsStateWithLifecycle()
    val sensitivity by vm.sensitivity.collectAsStateWithLifecycle()
    val screenshots by vm.screenshots.collectAsStateWithLifecycle()
    val note = MaterialTheme.typography.bodyMedium
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Column(Modifier.padding(top = Spacing.sm), verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
        val scanned = scannedWith
        if (scanned != null && scanned != sensitivity) {
            Text(stringResource(R.string.cleanup_blurry_sensitivity_changed, stringResource(scanned.label), stringResource(sensitivity.label)), style = note)
        }
        // The skipped note shares its row with the buttons, so the grid starts one row higher.
        FlowRow(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(Spacing.sm, Alignment.End),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            if (screenshots > 0) {
                Text(
                    pluralStringResource(R.plurals.n_screenshots_skipped_covered_by_the_screenshots_tool, screenshots, screenshots),
                    style = note,
                    color = muted,
                    modifier = Modifier.weight(1f),
                )
            }
            if (scanned != null && scanned != sensitivity) {
                TextButton(onClick = vm::scan) { Text(stringResource(R.string.scan_again)) }
            }
            TextButton(onClick = vm::showNewScan) { Text(stringResource(R.string.new_scan)) }
        }
    }
}

/** The tile's score, 0-1. The tab names what it measures, and TalkBack reads it with the percentage. */
@Composable
private fun ScoreBar(label: String, value: Float) {
    val fraction = value.coerceIn(0f, 1f)
    val percent = NumberFormat.getPercentInstance(LocalConfiguration.current.locales[0]).format(fraction.toDouble())
    LinearProgressIndicator(
        progress = { fraction },
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = Spacing.xs)
            .clearAndSetSemantics { contentDescription = "$label $percent" },
    )
}

@ThemePreviews
@Composable
private fun BlurryIdlePreview() = TidyTheme {
    CleanupToolScreen(
        title = stringResource(BlurryViewModel.TOOL.titleRes),
        icon = BlurryViewModel.TOOL.iconRes,
        explainer = stringResource(R.string.find_blurry_too_dark_and_overexposed_photos),
        emptyBody = stringResource(R.string.your_library_looks_clean),
        phase = ToolPhase.Idle,
        selected = emptyList(),
        onDelete = {},
        snackbar = remember { SnackbarHostState() },
        onScan = {},
        onCancel = {},
        onBack = {},
        idleOptions = { SensitivityPicker(BlurSensitivity.Medium) {} },
    ) {}
}
