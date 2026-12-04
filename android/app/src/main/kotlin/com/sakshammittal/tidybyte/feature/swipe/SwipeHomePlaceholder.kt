package com.sakshammittal.tidybyte.feature.swipe

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.sakshammittal.tidybyte.R
import com.sakshammittal.tidybyte.core.designsystem.component.EmptyState

/** Placeholder until AND-14. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SwipeHomePlaceholder() {
    val title = stringResource(R.string.swipe)
    Scaffold(topBar = { TopAppBar(title = { Text(title) }) }) { padding ->
        EmptyState(R.drawable.ic_tab_swipe, title, stringResource(R.string.shell_coming_later), Modifier.padding(padding).fillMaxSize())
    }
}
