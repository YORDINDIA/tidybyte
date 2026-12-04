package com.sakshammittal.tidybyte.feature.googlephotos

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.sakshammittal.tidybyte.R
import com.sakshammittal.tidybyte.core.designsystem.component.EmptyState
import com.sakshammittal.tidybyte.core.designsystem.component.ToolScaffold
import com.sakshammittal.tidybyte.core.designsystem.component.ToolState

/** Placeholder until AND-46. Settings shows its row only in a build with a Google client ID. */
@Composable
fun GooglePhotosPlaceholder(onBack: () -> Unit) {
    val title = stringResource(R.string.google_photos)
    ToolScaffold(title, ToolState.Empty, onBack, empty = {
        EmptyState(R.drawable.ic_photo_library, title, stringResource(R.string.shell_coming_later), Modifier.fillMaxSize())
    })
}
