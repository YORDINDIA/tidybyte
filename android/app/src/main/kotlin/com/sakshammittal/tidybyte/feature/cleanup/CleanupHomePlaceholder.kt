package com.sakshammittal.tidybyte.feature.cleanup

import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import com.sakshammittal.tidybyte.R
import com.sakshammittal.tidybyte.core.designsystem.iconRes
import com.sakshammittal.tidybyte.core.designsystem.theme.Spacing
import com.sakshammittal.tidybyte.core.designsystem.titleRes
import com.sakshammittal.tidybyte.core.media.api.CleanupTool
import com.sakshammittal.tidybyte.core.media.api.ToolCategory

/** Placeholder until AND-22: the 13 tools in their iOS groups. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CleanupHomePlaceholder(onOpen: (CleanupTool) -> Unit) {
    Scaffold(topBar = { TopAppBar(title = { Text(stringResource(R.string.cleanup)) }) }) { padding ->
        LazyColumn(contentPadding = padding) {
            ToolCategory.entries.forEach { category ->
                item(key = category.name, contentType = "header") {
                    Text(
                        stringResource(category.titleRes),
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier
                            .padding(start = Spacing.lg, end = Spacing.lg, top = Spacing.xl, bottom = Spacing.sm)
                            .semantics { heading() },
                    )
                }
                items(CleanupTool.entries.filter { it.category == category }, key = { it.key }, contentType = { "tool" }) { tool ->
                    ListItem(
                        onClick = { onOpen(tool) },
                        leadingContent = { Icon(painterResource(tool.iconRes), contentDescription = null) },
                        trailingContent = { Icon(painterResource(R.drawable.ic_chevron_right), contentDescription = null) },
                    ) { Text(stringResource(tool.titleRes)) }
                }
            }
        }
    }
}
