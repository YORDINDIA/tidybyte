package com.sakshammittal.tidybyte.feature.access

import com.sakshammittal.tidybyte.core.designsystem.theme.TidyTheme
import androidx.compose.ui.tooling.preview.Preview
import android.content.res.Configuration
import androidx.annotation.DrawableRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.sakshammittal.tidybyte.R
import com.sakshammittal.tidybyte.core.designsystem.theme.Spacing
import com.sakshammittal.tidybyte.core.platform.PermissionAsk
import java.text.NumberFormat

/**
 * The full-screen permission page (iOS `PhotoPermissionView`, PRD §2.12) in place of a tab's content while the app has
 * no library access. Allow Access shows the system dialog; once Android stops showing it, Open Settings is the way back.
 */
@Composable
fun PermissionPage(
    ask: PermissionAsk,
    requesting: Boolean,
    onAllow: () -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val forever = ask == PermissionAsk.DeniedForever
    CenteredPage(if (forever) R.drawable.ic_shield_lock else R.drawable.ic_photo_library, modifier) {
        Title(stringResource(if (forever) R.string.photo_access_is_off else R.string.tidybyte_needs_your_photos))
        Body(
            stringResource(
                if (forever) {
                    R.string.platform_ios_is_blocking_tidybyte_from_your_library_and_it_will_not_a
                } else {
                    R.string.platform_tidybyte_reviews_your_library_on_this_device_to_find_what_s
                },
            ),
        )
        Capabilities()
        if (forever) Body(stringResource(R.string.platform_in_settings_tap_photos_and_choose_full_access))
        if (forever) {
            Button(onClick = onOpenSettings, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.open_settings)) }
        } else {
            Button(onClick = onAllow, enabled = !requesting, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(stringResource(R.string.allow_access))
            }
        }
    }
}

/**
 * Partial access with nothing selected (iOS `limitedNoSelection`, SWIPE-09): the library reads as empty because the
 * user shared no photos, not because there are none.
 */
@Composable
fun SelectPhotosPage(onSelect: () -> Unit, onOpenSettings: () -> Unit, onRetry: () -> Unit, modifier: Modifier = Modifier) {
    CenteredPage(R.drawable.ic_photo_library, modifier) {
        Title(stringResource(R.string.no_photos_shared_yet))
        Body(stringResource(R.string.platform_tidybyte_has_permission_to_see_some_of_your_photos_but_none))
        Button(onClick = onSelect, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.access_select_photos)) }
        Row(horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
            TextButton(onClick = onOpenSettings) { Text(stringResource(R.string.open_settings)) }
            TextButton(onClick = onRetry) { Text(stringResource(R.string.try_again)) }
        }
    }
}

/**
 * Full access, but the library returns nothing (iOS `accessReturnedNothing`, PRD §2.12). If the gallery app shows
 * photos, the grant is broken; the steps reset it.
 */
@Composable
fun NoPhotosFoundPage(onOpenSettings: () -> Unit, onRetry: () -> Unit, modifier: Modifier = Modifier) {
    CenteredPage(R.drawable.ic_photo_library, modifier) {
        Title(stringResource(R.string.no_photos_found))
        Body(stringResource(R.string.platform_tidybyte_has_full_photo_access_but_the_library_returned_no_p))
        Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainer, modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(Spacing.lg), verticalArrangement = Arrangement.spacedBy(Spacing.md)) {
                listOf(
                    R.string.platform_open_the_photos_app_and_check_that_your_photos_are_still_the,
                    R.string.platform_in_settings_turn_tidybyte_s_photos_access_off_then_on_again,
                    R.string.come_back_here_and_tap_try_again,
                ).forEachIndexed { index, step ->
                    Row(horizontalArrangement = Arrangement.spacedBy(Spacing.md)) {
                        Text(
                            NumberFormat.getIntegerInstance().format(index + 1),
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        Text(stringResource(step), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                    }
                }
            }
        }
        Button(onClick = onOpenSettings, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.open_settings)) }
        TextButton(onClick = onRetry) { Text(stringResource(R.string.try_again)) }
    }
}

/**
 * Why to allow "Media management" (API 31+, SP2): without it Android shows a confirm dialog for every batch the app
 * trashes or moves. Optional; the app works without it.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ManageMediaSheet(onAllow: () -> Unit, onDismiss: () -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(start = Spacing.xxl, end = Spacing.xxl, bottom = Spacing.xxl),
            verticalArrangement = Arrangement.spacedBy(Spacing.md),
        ) {
            Text(
                stringResource(R.string.access_manage_media_title),
                style = MaterialTheme.typography.headlineSmall,
                modifier = Modifier.semantics { heading() },
            )
            Text(
                stringResource(R.string.access_manage_media_body),
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Spacing.sm, Alignment.End)) {
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.not_now)) }
                Button(onClick = onAllow) { Text(stringResource(R.string.access_manage_media_allow)) }
            }
        }
    }
}

/** A bare glyph and centered copy that scrolls when the font is large, centered when it fits. */
@Composable
private fun CenteredPage(@DrawableRes icon: Int, modifier: Modifier, content: @Composable ColumnScope.() -> Unit) {
    BoxWithConstraints(modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
        val minHeight = maxHeight
        Box(
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .heightIn(min = minHeight),
            contentAlignment = Alignment.Center,
        ) {
            Column(
                Modifier.widthIn(max = 560.dp).padding(horizontal = Spacing.xxl, vertical = Spacing.xxl),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(Spacing.lg),
            ) {
                Icon(
                    painterResource(icon),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(72.dp),
                )
                content()
            }
        }
    }
}

@Composable
private fun Title(text: String) = Text(
    text,
    style = MaterialTheme.typography.headlineSmall,
    textAlign = TextAlign.Center,
    modifier = Modifier.semantics { heading() },
)

@Composable
private fun Body(text: String) = Text(
    text,
    style = MaterialTheme.typography.bodyLarge,
    color = MaterialTheme.colorScheme.onSurfaceVariant,
    textAlign = TextAlign.Center,
)

/** What the access is for (iOS `capabilitiesCard`): four bare glyphs on one tonal surface. */
@Composable
private fun Capabilities() {
    Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainer, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(Spacing.lg), verticalArrangement = Arrangement.spacedBy(Spacing.md)) {
            Capability(R.drawable.ic_content_copy, R.string.find_exact_and_near_duplicate_photos)
            Capability(R.drawable.ic_blur_on, R.string.spot_blurry_dark_and_overexposed_shots)
            Capability(R.drawable.ic_hard_drive, R.string.surface_the_biggest_files_taking_up_space)
            Capability(R.drawable.ic_check_circle, R.string.delete_only_what_you_review_and_approve)
        }
    }
}

@Composable
private fun Capability(@DrawableRes icon: Int, text: Int) {
    Row(horizontalArrangement = Arrangement.spacedBy(Spacing.md), verticalAlignment = Alignment.CenterVertically) {
        Icon(painterResource(icon), contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
        Text(stringResource(text), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
    }
}

/** Light, dark and Arabic (RTL). */
@Preview(name = "Light")
@Preview(name = "Dark", uiMode = Configuration.UI_MODE_NIGHT_YES or Configuration.UI_MODE_TYPE_NORMAL)
@Preview(name = "Arabic", locale = "ar")
private annotation class ThemePreviews

@ThemePreviews
@Composable
private fun PermissionPagePreview() = TidyTheme { Surface { PermissionPage(PermissionAsk.NotAsked, requesting = false, onAllow = {}, onOpenSettings = {}) } }

@ThemePreviews
@Composable
private fun PermissionPageDeniedForeverPreview() =
    TidyTheme { Surface { PermissionPage(PermissionAsk.DeniedForever, requesting = false, onAllow = {}, onOpenSettings = {}) } }

@ThemePreviews
@Composable
private fun SelectPhotosPagePreview() = TidyTheme { Surface { SelectPhotosPage(onSelect = {}, onOpenSettings = {}, onRetry = {}) } }

@ThemePreviews
@Composable
private fun NoPhotosFoundPagePreview() = TidyTheme { Surface { NoPhotosFoundPage(onOpenSettings = {}, onRetry = {}) } }
