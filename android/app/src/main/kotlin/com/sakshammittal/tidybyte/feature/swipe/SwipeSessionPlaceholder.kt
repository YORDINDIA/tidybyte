package com.sakshammittal.tidybyte.feature.swipe

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.sakshammittal.tidybyte.R
import com.sakshammittal.tidybyte.core.designsystem.component.EmptyState
import com.sakshammittal.tidybyte.core.designsystem.component.ToolScaffold
import com.sakshammittal.tidybyte.core.designsystem.component.ToolState

/** Placeholder until AND-15/16. No placeholder opens it; it exists so every Route has a screen. */
@Composable
fun SwipeSessionPlaceholder(onBack: () -> Unit) {
    val title = stringResource(R.string.swipe)
    ToolScaffold(title, ToolState.Empty, onBack, empty = {
        EmptyState(R.drawable.ic_tab_swipe, title, stringResource(R.string.shell_coming_later), Modifier.fillMaxSize())
    })
}
