package com.sakshammittal.tidybyte.core.designsystem.component

import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/** The app's snackbar host: M3 snackbars, at most 560 dp wide (the iOS toast width) on large screens. */
@Composable
fun TidySnackbarHost(hostState: SnackbarHostState, modifier: Modifier = Modifier) {
    SnackbarHost(hostState, modifier) { data ->
        Snackbar(data, Modifier.widthIn(max = 560.dp), shape = MaterialTheme.shapes.large)
    }
}
