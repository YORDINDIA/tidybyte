package com.sakshammittal.tidybyte.feature.activity

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.sakshammittal.tidybyte.R
import com.sakshammittal.tidybyte.core.designsystem.component.EmptyState
import com.sakshammittal.tidybyte.core.designsystem.component.ToolScaffold
import com.sakshammittal.tidybyte.core.designsystem.component.ToolState

/** Placeholder until AND-39. */
@Composable
fun ActivityPlaceholder(onBack: () -> Unit) {
    val title = stringResource(R.string.activity_savings)
    ToolScaffold(title, ToolState.Empty, onBack, empty = {
        EmptyState(R.drawable.ic_bar_chart, title, stringResource(R.string.shell_coming_later), Modifier.fillMaxSize())
    })
}
