package com.sakshammittal.tidybyte.feature.cleanup

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import com.sakshammittal.tidybyte.R
import com.sakshammittal.tidybyte.core.designsystem.component.EmptyState
import com.sakshammittal.tidybyte.core.designsystem.component.ToolScaffold
import com.sakshammittal.tidybyte.core.designsystem.component.ToolState
import com.sakshammittal.tidybyte.core.designsystem.iconRes
import com.sakshammittal.tidybyte.core.designsystem.titleRes
import com.sakshammittal.tidybyte.core.media.api.CleanupTool

private val compressionTools = setOf(CleanupTool.MotionPhotos, CleanupTool.VideoCompression, CleanupTool.PhotoCompression)

/** Placeholder until each tool's story. The three Shrink tools open Compression history, as on iOS. */
@Composable
fun ToolPlaceholder(tool: CleanupTool, onBack: () -> Unit, onOpenHistory: () -> Unit) {
    val title = stringResource(tool.titleRes)
    ToolScaffold(
        title = title,
        state = ToolState.Empty,
        onBack = onBack,
        actions = {
            if (tool in compressionTools) {
                IconButton(onClick = onOpenHistory) {
                    Icon(painterResource(R.drawable.ic_history), contentDescription = stringResource(R.string.compression_history))
                }
            }
        },
        empty = { EmptyState(tool.iconRes, title, stringResource(R.string.shell_coming_later), Modifier.fillMaxSize()) },
    )
}
