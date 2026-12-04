package com.sakshammittal.tidybyte.feature.storage

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.sakshammittal.tidybyte.R
import com.sakshammittal.tidybyte.core.designsystem.component.EmptyState
import com.sakshammittal.tidybyte.core.designsystem.component.ToolScaffold
import com.sakshammittal.tidybyte.core.designsystem.component.ToolState

/** Placeholder until AND-50. Storage and Settings open it. */
@Composable
fun RecentlyDeletedPlaceholder(onBack: () -> Unit) {
    val title = stringResource(R.string.platform_recently_deleted)
    ToolScaffold(title, ToolState.Empty, onBack, empty = {
        EmptyState(R.drawable.ic_delete, title, stringResource(R.string.shell_coming_later), Modifier.fillMaxSize())
    })
}
