package com.sakshammittal.tidybyte.feature.cleanup.duplicates

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.sakshammittal.tidybyte.R
import com.sakshammittal.tidybyte.core.analysis.api.AnalysisEngine
import com.sakshammittal.tidybyte.core.data.api.ScanRepository
import com.sakshammittal.tidybyte.core.designsystem.theme.Spacing
import com.sakshammittal.tidybyte.core.designsystem.theme.TidyTheme
import com.sakshammittal.tidybyte.core.media.api.AccessRepository
import com.sakshammittal.tidybyte.core.media.api.MediaAccess
import com.sakshammittal.tidybyte.core.media.api.MediaRepository
import com.sakshammittal.tidybyte.core.media.api.ThumbnailLoader
import com.sakshammittal.tidybyte.core.media.delete.CleanupDeleteFlow
import com.sakshammittal.tidybyte.feature.cleanup.common.CleanupDeleteEffects
import com.sakshammittal.tidybyte.feature.cleanup.common.CleanupToolScreen
import com.sakshammittal.tidybyte.feature.cleanup.common.GroupComparisonPager
import com.sakshammittal.tidybyte.feature.cleanup.common.GroupList
import com.sakshammittal.tidybyte.feature.cleanup.common.GroupSort
import com.sakshammittal.tidybyte.feature.cleanup.common.SortMenu
import com.sakshammittal.tidybyte.feature.cleanup.common.ThemePreviews
import com.sakshammittal.tidybyte.feature.cleanup.common.ToolPhase
import com.sakshammittal.tidybyte.feature.cleanup.common.rememberToolPhase
import kotlinx.coroutines.CoroutineScope

/** Duplicates (AND-23). The dependencies come from `AppContainer`; [appScope] runs the scan and the deletes. */
@Composable
fun DuplicatesScreen(
    scans: ScanRepository,
    media: MediaRepository,
    access: AccessRepository,
    analysis: AnalysisEngine,
    thumbnails: ThumbnailLoader,
    deleteFlow: CleanupDeleteFlow,
    appScope: CoroutineScope,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    onSelectMore: () -> Unit = {},
) {
    val vm = viewModel {
        DuplicatesViewModel(createSavedStateHandle(), scans, media, access, deleteFlow, appScope, DuplicateScanner.of(analysis, thumbnails))
    }
    DuplicatesScreen(vm, scans, access, thumbnails, onBack, modifier, onSelectMore)
}

@Composable
internal fun DuplicatesScreen(
    vm: DuplicatesViewModel,
    scans: ScanRepository,
    access: AccessRepository,
    thumbnails: ThumbnailLoader,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    onSelectMore: () -> Unit = {},
) {
    val accessState by access.state.collectAsStateWithLifecycle()
    val toolPhase = rememberToolPhase(scans, DuplicatesViewModel.TOOL, vm.groupCount)
    // "New Scan" shows the scan types again over the saved result (iOS DUP-05).
    val phase = if (vm.newScan && (toolPhase == ToolPhase.Results || toolPhase == ToolPhase.Empty)) ToolPhase.Idle else toolPhase
    val open = vm.groups.firstOrNull { it.id == vm.openGroupId }?.takeIf { phase == ToolPhase.Results }
    BackHandler(open != null) { vm.open(null) }
    val snackbar = remember { SnackbarHostState() }
    CleanupDeleteEffects(vm.delete, snackbar)
    CleanupToolScreen(
        title = stringResource(R.string.duplicates),
        icon = R.drawable.ic_content_copy,
        explainer = stringResource(R.string.scan_your_library_for_exact_and_visually_similar_duplicates),
        emptyBody = stringResource(R.string.your_photo_library_is_clean),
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
        idleOptions = { ScanTypePicker(vm.scanType, vm::chooseType) },
        actions = { if (open == null) SortMenu(vm.sort, GroupSort.entries, { it.label }, vm::chooseSort) },
    ) {
        if (open != null) {
            GroupComparisonPager(open, vm.groupState.selection, vm.groupState::select, { vm.groupState.pick(open, it) }, thumbnails)
        } else {
            GroupList(
                vm.groups,
                vm.groupState.selection,
                thumbnails,
                caption = { stringResource(if (it.id in vm.exactIds) R.string.exact else R.string.visual) },
                onToggle = vm::toggle,
                onToggleGroup = vm::toggleGroup,
                onOpen = vm::open,
                onDeleteGroup = vm::deleteGroup,
                header = { item(key = "header", contentType = "header") { ResultsHeader(vm) } },
            )
        }
    }
}

/** Exact, Visual or All, with what each one finds. */
@Composable
private fun ScanTypePicker(selected: DuplicateScanType, onSelect: (DuplicateScanType) -> Unit) {
    Column(Modifier.widthIn(max = 480.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
        val types = DuplicateScanType.entries
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            types.forEachIndexed { index, type ->
                SegmentedButton(
                    selected = type == selected,
                    onClick = { onSelect(type) },
                    shape = SegmentedButtonDefaults.itemShape(index, types.size),
                ) {
                    // One line: at a large font scale the label shrinks rather than break mid-word.
                    Text(stringResource(type.label), maxLines = 1, autoSize = TextAutoSize.StepBased(maxFontSize = LocalTextStyle.current.fontSize))
                }
            }
        }
        Text(
            stringResource(selected.description),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
    }
}

/** Select All or Deselect All, New Scan, and the note that visual matches start unmarked. */
@Composable
private fun ResultsHeader(vm: DuplicatesViewModel) {
    Column(verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
        if (vm.groups.any { it.id !in vm.exactIds }) {
            Text(
                stringResource(R.string.visual_matches_are_not_selected_open_a_group_to_pick_or_tap),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Spacing.sm, Alignment.End)) {
            if (vm.allSelected) {
                TextButton(onClick = vm::deselectAll) { Text(stringResource(R.string.deselect_all)) }
            } else {
                TextButton(onClick = vm::selectAll) { Text(stringResource(R.string.select_all)) }
            }
            TextButton(onClick = vm::showNewScan) { Text(stringResource(R.string.new_scan)) }
        }
    }
}

@ThemePreviews
@Composable
private fun DuplicatesIdlePreview() = TidyTheme {
    CleanupToolScreen(
        title = stringResource(R.string.duplicates),
        icon = R.drawable.ic_content_copy,
        explainer = stringResource(R.string.scan_your_library_for_exact_and_visually_similar_duplicates),
        emptyBody = stringResource(R.string.your_photo_library_is_clean),
        phase = ToolPhase.Idle,
        selected = emptyList(),
        onDelete = {},
        snackbar = remember { SnackbarHostState() },
        onScan = {},
        onCancel = {},
        onBack = {},
        idleOptions = { ScanTypePicker(DuplicateScanType.All) {} },
    ) {}
}
