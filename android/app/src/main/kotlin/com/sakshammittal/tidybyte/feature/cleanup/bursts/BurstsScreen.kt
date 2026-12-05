package com.sakshammittal.tidybyte.feature.cleanup.bursts

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.sakshammittal.tidybyte.R
import com.sakshammittal.tidybyte.core.data.api.ScanRepository
import com.sakshammittal.tidybyte.core.designsystem.theme.Spacing
import com.sakshammittal.tidybyte.core.designsystem.theme.TidyTheme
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
import com.sakshammittal.tidybyte.feature.cleanup.common.rememberToolPhase
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.collectLatest

/** Burst Photos (AND-27). The dependencies come from `AppContainer`; [appScope] runs the scan and the deletes. */
@Composable
fun BurstsScreen(
    scans: ScanRepository,
    media: MediaRepository,
    access: AccessRepository,
    thumbnails: ThumbnailLoader,
    deleteFlow: CleanupDeleteFlow,
    appScope: CoroutineScope,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    onSelectMore: () -> Unit = {},
) {
    val vm = viewModel { BurstsViewModel(createSavedStateHandle(), scans, media, access, deleteFlow, appScope, BurstScanner.of(thumbnails)) }
    BurstsScreen(vm, scans, access, thumbnails, onBack, modifier, onSelectMore)
}

@Composable
internal fun BurstsScreen(
    vm: BurstsViewModel,
    scans: ScanRepository,
    access: AccessRepository,
    thumbnails: ThumbnailLoader,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    onSelectMore: () -> Unit = {},
) {
    val accessState by access.state.collectAsStateWithLifecycle()
    val phase = rememberToolPhase(scans, BurstsViewModel.TOOL, vm.groupCount)
    val open = vm.groups.firstOrNull { it.id == vm.openGroupId }?.takeIf { phase == ToolPhase.Results }
    BackHandler(open != null) { vm.open(null) }
    val snackbar = remember { SnackbarHostState() }
    CleanupDeleteEffects(vm.delete, snackbar)
    CollapseNotice(vm, snackbar)
    CleanupToolScreen(
        title = stringResource(R.string.burst_photos),
        icon = R.drawable.ic_burst_mode,
        explainer = stringResource(R.string.clean_up_burst_sequences),
        emptyBody = stringResource(R.string.you_don_t_have_any_burst_photo_groups),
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
        actions = { if (open == null) SortMenu(vm.sort, GroupSort.entries, { it.label }, vm::chooseSort) },
    ) {
        if (open != null) {
            GroupComparisonPager(open, vm.groupState.selection, { vm.select(open, it) }, { vm.setKeeper(open, it) }, thumbnails)
        } else {
            GroupList(
                vm.groups,
                vm.groupState.selection,
                thumbnails,
                caption = { stringResource(keeperReason(it, vm.covers, vm.groupState.picks)) },
                onToggle = vm::toggle,
                onToggleGroup = vm::toggleGroup,
                onOpen = vm::open,
                header = { item(key = "header", contentType = "header") { Summary(vm) } },
            )
        }
    }
}

/**
 * "N bursts cleaned down to single photos" (iOS `collapseNotice`, a toast), shown while [BurstsViewModel.collapsed] is
 * set. It waits for the delete snackbar: a new delete outcome replaces any snackbar, and a burst list that collapses
 * completely shows Nothing found, not the list. Restore and a new scan clear the count, which takes the notice away.
 */
@Composable
private fun CollapseNotice(vm: BurstsViewModel, snackbar: SnackbarHostState) {
    val resources = LocalResources.current
    LaunchedEffect(vm) {
        snapshotFlow { if (vm.delete.outcome == null) vm.collapsed else 0 }
            .collectLatest { count ->
                if (count == 0) return@collectLatest
                snackbar.showSnackbar(
                    if (count == 1) {
                        resources.getString(R.string.s_1_burst_cleaned_down_to_a_single_photo)
                    } else {
                        resources.getString(R.string.n_bursts_cleaned_down_to_single_photos, count)
                    },
                )
                vm.dismissNotice()
            }
    }
}

/** The group count, what Auto-Clean removes, Scan Again and Auto-Clean. */
@Composable
private fun Summary(vm: BurstsViewModel) {
    val context = LocalContext.current
    val total = vm.groups.sumOf { it.items.size }
    val removable = vm.autoClean.size
    val bytes = if (vm.autoClean.any { it.sizeBytes <= 0 }) "–" else Formatters.fileSize(context, vm.autoClean.sumOf { it.sizeBytes })
    FlowRow(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(Spacing.sm, Alignment.End),
        verticalArrangement = Arrangement.spacedBy(Spacing.sm),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(pluralStringResource(R.plurals.n_burst_group, vm.groups.size, vm.groups.size), style = MaterialTheme.typography.titleMedium)
            Text(
                pluralStringResource(R.plurals.n_total_n_removable_x, removable, total, removable, bytes),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        TextButton(onClick = vm::scan) { Text(stringResource(R.string.scan_again)) }
        FilledTonalButton(onClick = vm::autoCleanAll, enabled = removable > 0, modifier = Modifier.heightIn(min = 48.dp)) {
            Text(stringResource(R.string.auto_clean))
        }
    }
}

@ThemePreviews
@Composable
private fun BurstsIdlePreview() = TidyTheme {
    CleanupToolScreen(
        title = stringResource(R.string.burst_photos),
        icon = R.drawable.ic_burst_mode,
        explainer = stringResource(R.string.clean_up_burst_sequences),
        emptyBody = stringResource(R.string.you_don_t_have_any_burst_photo_groups),
        phase = ToolPhase.Idle,
        selected = emptyList(),
        onDelete = {},
        snackbar = remember { SnackbarHostState() },
        onScan = {},
        onCancel = {},
        onBack = {},
    ) {}
}
