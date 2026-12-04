package com.sakshammittal.tidybyte.feature.settings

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

/**
 * Placeholder until AND-40: the screens Settings opens. [onOpenGooglePhotos] is null when the build has no
 * Google client ID, which hides the row.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsPlaceholder(onOpenSwipeGuide: () -> Unit, onOpenRecentlyDeleted: () -> Unit, onOpenGooglePhotos: (() -> Unit)?) {
    Scaffold(topBar = { TopAppBar(title = { Text(stringResource(R.string.settings)) }) }) { padding ->
        Column(Modifier.padding(padding)) {
            Row(R.drawable.ic_gesture, stringResource(R.string.swipe_guide), onOpenSwipeGuide)
            Row(R.drawable.ic_delete, stringResource(R.string.platform_recently_deleted), onOpenRecentlyDeleted)
            if (onOpenGooglePhotos != null) Row(R.drawable.ic_photo_library, stringResource(R.string.google_photos), onOpenGooglePhotos)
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
