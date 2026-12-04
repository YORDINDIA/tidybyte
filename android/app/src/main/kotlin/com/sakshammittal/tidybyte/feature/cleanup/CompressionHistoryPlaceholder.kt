package com.sakshammittal.tidybyte.feature.cleanup

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.sakshammittal.tidybyte.R
import com.sakshammittal.tidybyte.core.designsystem.component.EmptyState
import com.sakshammittal.tidybyte.core.designsystem.component.ToolScaffold
import com.sakshammittal.tidybyte.core.designsystem.component.ToolState

/** Placeholder until AND-35 (PRD §3.3 Compression history). */
@Composable
fun CompressionHistoryPlaceholder(onBack: () -> Unit) {
    val title = stringResource(R.string.compression_history)
    ToolScaffold(title, ToolState.Empty, onBack, empty = {
        EmptyState(R.drawable.ic_history, title, stringResource(R.string.shell_coming_later), Modifier.fillMaxSize())
    })
}
