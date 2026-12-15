package com.sakshammittal.tidybyte.core.designsystem.component

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.sakshammittal.tidybyte.R
import com.sakshammittal.tidybyte.core.designsystem.theme.LocalTidyColors
import com.sakshammittal.tidybyte.core.designsystem.theme.Spacing
import com.sakshammittal.tidybyte.core.platform.Formatters

/**
 * Bottom bar with one delete button: "Delete 12 · 48 MB", or "Delete 12" when [bytes] is null (a size is
 * unknown, SAFE-19). Disabled at 0. The button only asks; show [DestructiveConfirmDialog] before any trash.
 */
@Composable
fun DeleteActionBar(count: Int, bytes: Long?, onDelete: () -> Unit, modifier: Modifier = Modifier) {
    val tidy = LocalTidyColors.current
    val label = if (bytes == null) {
        pluralStringResource(R.plurals.delete_n, count, count)
    } else {
        pluralStringResource(R.plurals.designsystem_delete_n_size, count, count, Formatters.fileSize(LocalContext.current, bytes))
    }
    Surface(modifier, color = panelColor) {
        Button(
            onClick = onDelete,
            enabled = count > 0 && LocalMediaChangesEnabled.current,
            colors = ButtonDefaults.buttonColors(containerColor = tidy.deleteFill, contentColor = tidy.onFill),
            modifier = Modifier
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom))
                .padding(horizontal = Spacing.lg, vertical = Spacing.sm)
                .fillMaxWidth()
                .heightIn(min = 52.dp),
        ) {
            Icon(painterResource(R.drawable.ic_delete), contentDescription = null, modifier = Modifier.size(ButtonDefaults.IconSize))
            Spacer(Modifier.width(ButtonDefaults.IconSpacing))
            Text(label, style = MaterialTheme.typography.titleSmall, textAlign = TextAlign.Center)
        }
    }
}
