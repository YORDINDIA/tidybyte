package com.sakshammittal.tidybyte.feature.storage

import androidx.annotation.DrawableRes
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import com.sakshammittal.tidybyte.R

/** Placeholder until AND-37: the two screens Storage opens. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StoragePlaceholder(onOpenActivity: () -> Unit, onOpenRecentlyDeleted: () -> Unit) {
    Scaffold(topBar = { TopAppBar(title = { Text(stringResource(R.string.storage)) }) }) { padding ->
        Column(Modifier.padding(padding)) {
            Row(R.drawable.ic_bar_chart, stringResource(R.string.activity_savings), onOpenActivity)
            Row(R.drawable.ic_delete, stringResource(R.string.platform_recently_deleted), onOpenRecentlyDeleted)
        }
    }
}

@Composable
private fun Row(@DrawableRes icon: Int, title: String, onClick: () -> Unit) {
    ListItem(
        onClick = onClick,
        leadingContent = { Icon(painterResource(icon), contentDescription = null) },
        trailingContent = { Icon(painterResource(R.drawable.ic_chevron_right), contentDescription = null) },
    ) { Text(title) }
}
