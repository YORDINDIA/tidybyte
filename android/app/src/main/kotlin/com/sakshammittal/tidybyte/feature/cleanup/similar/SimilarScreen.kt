package com.sakshammittal.tidybyte.feature.cleanup.similar

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.sakshammittal.tidybyte.R
import com.sakshammittal.tidybyte.core.analysis.api.AnalysisEngine
import com.sakshammittal.tidybyte.core.data.api.ScanRepository
import com.sakshammittal.tidybyte.core.data.prefs.Preferences
import com.sakshammittal.tidybyte.core.designsystem.iconRes
import com.sakshammittal.tidybyte.core.designsystem.theme.Spacing
import com.sakshammittal.tidybyte.core.designsystem.theme.TidyTheme
import com.sakshammittal.tidybyte.core.designsystem.titleRes
import com.sakshammittal.tidybyte.core.media.api.AccessRepository
import com.sakshammittal.tidybyte.core.media.api.MediaAccess
import com.sakshammittal.tidybyte.core.media.api.MediaRepository
import com.sakshammittal.tidybyte.core.media.api.ThumbnailLoader
import com.sakshammittal.tidybyte.core.media.delete.CleanupDeleteFlow
import com.sakshammittal.tidybyte.core.platform.Formatters
import com.sakshammittal.tidybyte.feature.cleanup.common.CleanupDeleteEffects
import com.sakshammittal.tidybyte.feature.cleanup.common.CleanupToolScreen
import com.sakshammittal.tidybyte.feature.cleanup.common.GroupComparisonPager
import com.sakshammittal.tidybyte.feature.cleanup.common.GroupList
import com.sakshammittal.tidybyte.feature.cleanup.common.GroupSort
import com.sakshammittal.tidybyte.feature.cleanup.common.SortMenu
import com.sakshammittal.tidybyte.feature.cleanup.common.ThemePreviews
import com.sakshammittal.tidybyte.feature.cleanup.common.ToolPhase
import com.sakshammittal.tidybyte.feature.cleanup.common.extraCount
import com.sakshammittal.tidybyte.feature.cleanup.common.rememberToolPhase
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope

/** Similar Photos (AND-24). The dependencies come from `AppContainer`; [appScope] runs the scan and the deletes. */
@Composable
fun SimilarScreen(
    scans: ScanRepository,
    media: MediaRepository,
    access: AccessRepository,
    analysis: AnalysisEngine,
    thumbnails: ThumbnailLoader,
    deleteFlow: CleanupDeleteFlow,
    appScope: CoroutineScope,
    preferences: Preferences,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    onSelectMore: () -> Unit = {},
) {
    val vm = viewModel {
        SimilarViewModel(
            createSavedStateHandle(), scans, media, access, deleteFlow, appScope, preferences, SimilarScanner.of(analysis, thumbnails),
        )
    }
    SimilarScreen(vm, scans, access, thumbnails, onBack, modifier, onSelectMore)
}

@Composable
internal fun SimilarScreen(
    vm: SimilarViewModel,
    scans: ScanRepository,
    access: AccessRepository,
    thumbnails: ThumbnailLoader,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    onSelectMore: () -> Unit = {},
) {
    val accessState by access.state.collectAsStateWithLifecycle()
    val toolPhase = rememberToolPhase(scans, SimilarViewModel.TOOL, vm.groupCount)
    // "New Scan" shows the time window again over the saved result.
    val phase = if (vm.newScan && (toolPhase == ToolPhase.Results || toolPhase == ToolPhase.Empty)) ToolPhase.Idle else toolPhase
    val open = vm.groups.firstOrNull { it.id == vm.openGroupId }?.takeIf { phase == ToolPhase.Results }
    BackHandler(open != null) { vm.open(null) }
    val snackbar = remember { SnackbarHostState() }
    CleanupDeleteEffects(vm.delete, snackbar)
    CleanupToolScreen(
        title = stringResource(SimilarViewModel.TOOL.titleRes),
        icon = SimilarViewModel.TOOL.iconRes,
        explainer = stringResource(R.string.groups_photos_taken_within_n_seconds_of_each_other, vm.windowSeconds.roundToInt()),
        emptyBody = stringResource(R.string.your_library_looks_clean),
        phase = phase,
        selected = vm.selected,
        onDelete = vm::deleteSelected,
        snackbar = snackbar,
        onScan = vm::scan,
        onCancel = vm::cancel,
        onBack = { if (open != null) vm.open(null) else onBack() },
        modifier = modifier,
        partialAccess = accessState.media == MediaAccess.Partial,
        onSelectMore = onSelectMore,
        skipped = vm.skipped,
        idleOptions = { WindowSlider(vm.windowSeconds, vm::setWindow) },
        actions = { if (open == null) SortMenu(vm.sort, GroupSort.entries, { it.label }, vm::chooseSort) },
    ) {
        if (open != null) {
            GroupComparisonPager(open, vm.groupState.selection, vm.groupState::select, { vm.groupState.pick(open, it) }, thumbnails, quality = vm::quality)
        } else {
            GroupList(
                vm.groups,
                vm.groupState.selection,
                thumbnails,
                caption = { caption(vm.reason(it)) },
                onToggle = vm::toggle,
                onToggleGroup = vm::toggleGroup,
                onOpen = vm::open,
                onDeleteGroup = vm::deleteGroup,
                header = { item(key = "header", contentType = "header") { ResultsHeader(vm) } },
            )
        }
    }
}

/** "Kept: your choice" after Keep as Best, else "Recommended to keep: Sharpest" and the like. */
@Composable
private fun caption(reason: BestReason): String =
    if (reason == BestReason.YourChoice) stringResource(R.string.kept_your_choice) else stringResource(R.string.recommended_to_keep_x, stringResource(reason.label))

/** The time window, 1-60 s in whole seconds. It moves at once and saves the setting when the drag ends. */
@Composable
private fun WindowSlider(seconds: Double, onChange: (Double) -> Unit) {
    var value by remember(seconds) { mutableFloatStateOf(seconds.toFloat()) }
    val label = stringResource(R.string.time_window_n_s, value.roundToInt())
    Column(Modifier.widthIn(max = 480.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
        Text(label, style = MaterialTheme.typography.labelLarge)
        Slider(
            value = value,
            // Whole seconds without `steps`: 58 tick marks would turn the track into a row of dots.
            onValueChange = { value = it.roundToInt().toFloat() },
            onValueChangeFinished = { onChange(value.toDouble()) },
            valueRange = SimilarViewModel.MIN_WINDOW.toFloat()..SimilarViewModel.MAX_WINDOW.toFloat(),
            modifier = Modifier.semantics { stateDescription = label },
        )
    }
}

/** The group count, the extras and the selected size, the hint when nothing is marked, Select All and New Scan. */
@Composable
private fun ResultsHeader(vm: SimilarViewModel) {
    val context = LocalContext.current
    val extras = vm.groups.extraCount()
    val bytes = if (vm.selected.any { it.sizeBytes <= 0 }) "–" else Formatters.fileSize(context, vm.selected.sumOf { it.sizeBytes })
    Column(verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
        Text(pluralStringResource(R.plurals.n_group_found, vm.groups.size, vm.groups.size), style = MaterialTheme.typography.titleMedium)
        Text(
            pluralStringResource(R.plurals.n_extras_x_selected, extras, extras, bytes),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (vm.groupState.selection.keys.isEmpty()) {
            Text(
                stringResource(
                    if (vm.hasSuggestions) R.string.nothing_is_selected_tap_the_circles_to_pick_or_tap_select_al else R.string.nothing_is_selected_tap_the_circles_to_pick,
                ),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Spacing.sm, Alignment.End)) {
            val marked = vm.groupState.selection.keys.isNotEmpty()
            if (vm.allSuggestedSelected || (marked && !vm.hasSuggestions)) {
                TextButton(onClick = vm::deselectAll) { Text(stringResource(R.string.deselect_all)) }
            } else if (vm.hasSuggestions) {
                TextButton(onClick = vm::selectSuggested) { Text(stringResource(R.string.select_all)) }
            }
            TextButton(onClick = vm::showNewScan) { Text(stringResource(R.string.new_scan)) }
        }
    }
}

@ThemePreviews
@Composable
private fun SimilarIdlePreview() = TidyTheme {
    CleanupToolScreen(
        title = stringResource(R.string.similar_photos),
        icon = SimilarViewModel.TOOL.iconRes,
        explainer = stringResource(R.string.groups_photos_taken_within_n_seconds_of_each_other, 5),
        emptyBody = stringResource(R.string.your_library_looks_clean),
        phase = ToolPhase.Idle,
        selected = emptyList(),
        onDelete = {},
        snackbar = remember { SnackbarHostState() },
        onScan = {},
        onCancel = {},
        onBack = {},
        idleOptions = { WindowSlider(5.0) {} },
    ) {}
}
