package com.sakshammittal.tidybyte.core.designsystem.component

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import com.sakshammittal.tidybyte.R
import com.sakshammittal.tidybyte.core.designsystem.theme.Spacing

/** Which slot [ToolScaffold] shows. */
enum class ToolState { Idle, Scanning, Empty, Error, Results }

/**
 * The frame of every Cleanup tool: a top app bar with back and [actions], and one slot per [ToolState].
 * Slots fill the area between the bars.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ToolScaffold(
    title: String,
    state: ToolState,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    actions: @Composable RowScope.() -> Unit = {},
    bottomBar: @Composable () -> Unit = {},
    snackbarHost: @Composable () -> Unit = {},
    idle: @Composable () -> Unit = {},
    scanning: @Composable () -> Unit = {},
    empty: @Composable () -> Unit = {},
    error: @Composable () -> Unit = {},
    results: @Composable () -> Unit = {},
) {
    Scaffold(
        modifier = modifier,
        containerColor = canvasColor,
        topBar = {
            // Give large text the full width: localized titles shouldn't compete with back/sort/history icons.
            val stackedTitle = LocalDensity.current.fontScale >= 1.3f
            Column {
                TopAppBar(
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = canvasColor),
                    title = {
                        if (!stackedTitle) {
                            Text(
                                title,
                                Modifier.semantics { heading() },
                                style = MaterialTheme.typography.titleLarge,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    },
                    navigationIcon = {
                        IconButton(onClick = onBack) {
                            TonalIcon(R.drawable.ic_arrow_back, description = stringResource(R.string.designsystem_back))
                        }
                    },
                    actions = actions,
                )
                if (stackedTitle) {
                    Text(
                        title,
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.fillMaxWidth()
                            .padding(horizontal = Spacing.lg, vertical = Spacing.sm)
                            .semantics { heading() },
                    )
                }
            }
        },
        bottomBar = bottomBar,
        snackbarHost = snackbarHost,
    ) { padding ->
        Box(Modifier.padding(padding).fillMaxSize()) {
            when (state) {
                ToolState.Idle -> idle()
                ToolState.Scanning -> scanning()
                ToolState.Empty -> empty()
                ToolState.Error -> error()
                ToolState.Results -> results()
            }
        }
    }
}
