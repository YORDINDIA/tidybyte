package com.sakshammittal.tidybyte.feature.access

import android.content.res.Configuration
import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.sakshammittal.tidybyte.R
import com.sakshammittal.tidybyte.core.designsystem.component.Panel
import com.sakshammittal.tidybyte.core.designsystem.component.PhotoStack
import com.sakshammittal.tidybyte.core.designsystem.component.TonalIcon
import com.sakshammittal.tidybyte.core.designsystem.component.canvasColor
import com.sakshammittal.tidybyte.core.designsystem.theme.Spacing
import com.sakshammittal.tidybyte.core.designsystem.theme.TidyTheme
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
    CenteredPage(
        icon = if (forever) R.drawable.ic_shield_lock else R.drawable.ic_photo_library,
        modifier = modifier,
        primaryAction = {
            Button(
                onClick = if (forever) onOpenSettings else onAllow,
                enabled = forever || !requesting,
                modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
            ) {
                Text(stringResource(if (forever) R.string.open_settings else R.string.allow_access), textAlign = TextAlign.Center)
            }
        },
    ) {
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
        Button(onClick = onSelect, modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)) { Text(stringResource(R.string.access_select_photos)) }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(Spacing.sm, Alignment.CenterHorizontally)) {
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
        Panel {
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
        Button(onClick = onOpenSettings, modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)) { Text(stringResource(R.string.open_settings)) }
        TextButton(onClick = onRetry) { Text(stringResource(R.string.try_again)) }
    }
}

/** Let the explanation scroll on short screens. Keep the permission action within reach. */
@Composable
private fun CenteredPage(
    @DrawableRes icon: Int,
    modifier: Modifier,
    primaryAction: (@Composable () -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    BoxWithConstraints(modifier.fillMaxSize().background(canvasColor).windowInsetsPadding(WindowInsets.safeDrawing)) {
        val showArt = maxHeight >= 560.dp && LocalDensity.current.fontScale < 1.5f
        Column(
            Modifier.fillMaxSize(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Column(
                Modifier.weight(1f, fill = false).widthIn(max = 560.dp).fillMaxWidth()
                    .verticalScroll(rememberScrollState()).padding(Spacing.xxl),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(Spacing.lg),
            ) {
                if (showArt) {
                    if (icon == R.drawable.ic_photo_library) PhotoStack(width = 124.dp)
                    else TonalIcon(icon, diameter = 96.dp)
                }
                content()
            }
            if (primaryAction != null) {
                Box(
                    Modifier.widthIn(max = 560.dp).fillMaxWidth()
                        .padding(start = Spacing.xxl, end = Spacing.xxl, top = Spacing.sm, bottom = Spacing.lg),
                ) {
                    primaryAction()
                }
            }
        }
    }
}

@Composable
private fun Title(text: String) = Text(
    text,
    style = MaterialTheme.typography.headlineSmall,
    fontWeight = FontWeight.Bold,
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

/** What the access is for (iOS `capabilitiesCard`): one row per capability. */
@Composable
private fun Capabilities() {
    Panel {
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
        TonalIcon(icon, diameter = 34.dp)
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
