package com.sakshammittal.tidybyte.feature.onboarding

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.sakshammittal.tidybyte.R
import com.sakshammittal.tidybyte.core.designsystem.component.EmptyState
import com.sakshammittal.tidybyte.core.designsystem.component.ToolScaffold
import com.sakshammittal.tidybyte.core.designsystem.component.ToolState

/** Placeholder until AND-43. Settings > Swipe Guide opens it; first run does not yet. */
@Composable
fun OnboardingPlaceholder(onBack: () -> Unit) {
    val title = stringResource(R.string.swipe_guide)
    ToolScaffold(title, ToolState.Empty, onBack, empty = {
        EmptyState(R.drawable.ic_gesture, title, stringResource(R.string.shell_coming_later), Modifier.fillMaxSize())
    })
}
