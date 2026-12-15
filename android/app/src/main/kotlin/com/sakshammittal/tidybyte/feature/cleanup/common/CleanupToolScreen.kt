package com.sakshammittal.tidybyte.feature.cleanup.common

import androidx.annotation.DrawableRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.sakshammittal.tidybyte.R
import com.sakshammittal.tidybyte.core.designsystem.component.DeleteActionBar
import com.sakshammittal.tidybyte.core.designsystem.component.EmptyState
import com.sakshammittal.tidybyte.core.designsystem.component.LimitedAccessBanner
import com.sakshammittal.tidybyte.core.designsystem.component.LoadingState
import com.sakshammittal.tidybyte.core.designsystem.component.TidySnackbarHost
import com.sakshammittal.tidybyte.core.designsystem.component.TonalIcon
import com.sakshammittal.tidybyte.core.designsystem.component.ToolScaffold
import com.sakshammittal.tidybyte.core.designsystem.component.ToolState
import com.sakshammittal.tidybyte.core.designsystem.theme.Spacing
import com.sakshammittal.tidybyte.core.designsystem.theme.TidyTheme
import com.sakshammittal.tidybyte.core.media.api.MediaItem
import java.text.NumberFormat

/**
 * The shared screen of every Cleanup tool (iOS `CleanupToolScaffold`, PRD §3.0) on [ToolScaffold]: the explainer and
 * Start Scan, the scan percent and Cancel, Nothing found, the error and Try Again, and the results with the delete bar,
 * which shows once something is selected.
 *
 * [selected] is what the delete bar counts; [onDelete] is `delete.request(selected)` on the tool's
 * [CleanupDeleteState], and the tool runs [CleanupDeleteEffects] with the same [snackbar]. Under [partialAccess] the
 * banner shows. [skipped] says how many items the results do not cover, on the results and on Nothing found.
 * [onReviewInSwipe] null hides Review with Swipe: each tool builds its own deck key (PRD §2.1), and some have none. [idleOptions] (for example a scan type) shows above Start Scan.
 * [bottomBar] replaces the delete bar of the results (the compression tools).
 */
@Composable
fun CleanupToolScreen(
    title: String,
    @DrawableRes icon: Int,
    explainer: String,
    emptyBody: String,
    phase: ToolPhase,
    selected: List<MediaItem>,
    onDelete: () -> Unit,
    snackbar: SnackbarHostState,
    onScan: () -> Unit,
    onCancel: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    partialAccess: Boolean = false,
    onSelectMore: () -> Unit = {},
    skipped: Int = 0,
    onReviewInSwipe: (() -> Unit)? = null,
    idleOptions: (@Composable () -> Unit)? = null,
    actions: @Composable RowScope.() -> Unit = {},
    /** Shown in every phase, after [actions]: a way out that must not vanish with the results (Compression History). */
    alwaysActions: @Composable RowScope.() -> Unit = {},
    bottomBar: (@Composable () -> Unit)? = null,
    results: @Composable () -> Unit,
) {
    val state = when (phase) {
        ToolPhase.Loading, ToolPhase.Idle -> ToolState.Idle
        is ToolPhase.Scanning -> ToolState.Scanning
        is ToolPhase.Failed -> ToolState.Error
        ToolPhase.Empty -> ToolState.Empty
        ToolPhase.Results -> ToolState.Results
    }
    ToolScaffold(
        title = title,
        state = state,
        onBack = onBack,
        modifier = modifier,
        actions = {
            if (phase == ToolPhase.Results) actions()
            alwaysActions()
        },
        bottomBar = {
            if (phase == ToolPhase.Results && bottomBar != null) {
                bottomBar()
            } else if (phase == ToolPhase.Results && selected.isNotEmpty()) {
                // Only with a selection: a disabled "Delete 0" bar took a row on every results screen and read as an error.
                // An unknown size (0) makes the total unknown: the bar then shows the count only (SAFE-19).
                val bytes = if (selected.any { it.sizeBytes <= 0 }) null else selected.sumOf { it.sizeBytes }
                DeleteActionBar(selected.size, bytes, onDelete = onDelete)
            }
        },
        snackbarHost = { TidySnackbarHost(snackbar) },
        idle = {
            if (phase == ToolPhase.Loading) {
                LoadingState()
            } else if (phase == ToolPhase.Idle) {
                WithBanner(partialAccess, onSelectMore) {
                    Centered(Modifier.weight(1f)) {
                        EmptyState(icon, title, explainer) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(Spacing.lg)) {
                                idleOptions?.invoke()
                                Button(onClick = onScan, modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)) { Text(stringResource(R.string.start_scan)) }
                            }
                        }
                    }
                }
            }
        },
        scanning = { Scanning((phase as? ToolPhase.Scanning)?.progress ?: 0f, onCancel) },
        empty = {
            WithBanner(partialAccess, onSelectMore) {
                Centered(Modifier.weight(1f)) {
                    // Do not claim the library is clean when the scan skipped files.
                    EmptyState(
                        icon = if (skipped > 0) R.drawable.ic_info else R.drawable.ic_check_circle,
                        title = stringResource(R.string.cleanup_nothing_found),
                        body = if (skipped > 0) pluralStringResource(R.plurals.cleanup_n_skipped, skipped, skipped) else emptyBody,
                    ) {
                        FilledTonalButton(onClick = onScan, modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)) {
                            Text(stringResource(R.string.scan_again))
                        }
                    }
                }
            }
        },
        error = {
            Centered {
                EmptyState(
                    icon,
                    stringResource(R.string.something_went_wrong),
                    (phase as? ToolPhase.Failed)?.error?.localizedMessage.orEmpty(),
                ) {
                    Button(onClick = onScan, modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)) { Text(stringResource(R.string.try_again)) }
                }
            }
        },
        results = {
            WithBanner(partialAccess, onSelectMore) {
                if (skipped > 0 || onReviewInSwipe != null) {
                    FlowRow(
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = Spacing.lg),
                        horizontalArrangement = Arrangement.spacedBy(Spacing.sm, Alignment.End),
                        itemVerticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (skipped > 0) {
                            Text(
                                pluralStringResource(R.plurals.cleanup_n_skipped, skipped, skipped),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.weight(1f),
                            )
                        }
                        if (onReviewInSwipe != null) {
                            TextButton(onClick = onReviewInSwipe) { Text(stringResource(R.string.review_with_swipe)) }
                        }
                    }
                }
                Box(Modifier.weight(1f)) { results() }
            }
        },
    )
}

/** The partial-access banner over a state's content (PRD §1.4: first on each tool). */
@Composable
private fun WithBanner(partialAccess: Boolean, onSelectMore: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxSize()) {
        if (partialAccess) {
            LimitedAccessBanner(onSelectMore, Modifier.padding(start = Spacing.lg, end = Spacing.lg, bottom = Spacing.sm))
        }
        content()
    }
}

/** Centered when it fits, scrolls at large font sizes. */
@Composable
private fun Centered(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val minHeight = maxHeight
        Box(
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .heightIn(min = minHeight),
            contentAlignment = Alignment.Center,
        ) { content() }
    }
}

/** The scan percent ("37%" in the user's locale), a bar and Cancel. */
@Composable
private fun Scanning(progress: Float, onCancel: () -> Unit) {
    val locale = LocalConfiguration.current.locales[0]
    val percent = NumberFormat.getPercentInstance(locale).format(progress.coerceIn(0f, 1f).toDouble())
    Centered {
        Column(
            Modifier
                .widthIn(max = 560.dp)
                .fillMaxWidth()
                .padding(horizontal = Spacing.xxl, vertical = Spacing.xxl),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(Spacing.md),
        ) {
            TonalIcon(R.drawable.ic_search, diameter = 80.dp)
            Text(stringResource(R.string.scanning), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
            LinearProgressIndicator(
                progress = { progress.coerceIn(0f, 1f) },
                modifier = Modifier
                    .fillMaxWidth()
                    .semantics { progressBarRangeInfo = ProgressBarRangeInfo(progress.coerceIn(0f, 1f), 0f..1f) },
            )
            Text(percent, style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.primary)
            OutlinedButton(onClick = onCancel, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(stringResource(R.string.cancel))
            }
        }
    }
}

@Composable
private fun ToolScreenPreview(phase: ToolPhase, partialAccess: Boolean = false) = TidyTheme {
    CleanupToolScreen(
        title = "Screenshots",
        icon = R.drawable.ic_screenshot,
        explainer = "Find screenshots you no longer need.",
        emptyBody = "No screenshots in your library.",
        phase = phase,
        selected = emptyList<MediaItem>(),
        onDelete = {},
        snackbar = remember { androidx.compose.material3.SnackbarHostState() },
        onScan = {},
        onCancel = {},
        onBack = {},
        partialAccess = partialAccess,
        skipped = if (partialAccess) 12 else 0,
        onReviewInSwipe = {},
    ) { Text("Results", Modifier.padding(Spacing.lg)) }
}

@ThemePreviews
@Composable
private fun ToolIdlePreview() = ToolScreenPreview(ToolPhase.Idle)

@ThemePreviews
@Composable
private fun ToolScanningPreview() = ToolScreenPreview(ToolPhase.Scanning(0.37f))

@ThemePreviews
@Composable
private fun ToolEmptyPreview() = ToolScreenPreview(ToolPhase.Empty)

@ThemePreviews
@Composable
private fun ToolFailedPreview() = ToolScreenPreview(ToolPhase.Failed(IllegalStateException("The library could not be read.")))

@ThemePreviews
@Composable
private fun ToolResultsPreview() = ToolScreenPreview(ToolPhase.Results, partialAccess = true)
