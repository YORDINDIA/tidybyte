package com.sakshammittal.tidybyte.core.designsystem.component

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import com.sakshammittal.tidybyte.R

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
        topBar = {
            TopAppBar(
                title = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(painterResource(R.drawable.ic_arrow_back), contentDescription = stringResource(R.string.designsystem_back))
                    }
                },
                actions = actions,
            )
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
