package com.sakshammittal.tidybyte.feature.settings

import android.Manifest
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatDelegate
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.selection.toggleable
import androidx.annotation.StringRes
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.core.os.LocaleListCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.sakshammittal.tidybyte.BuildConfig
import com.sakshammittal.tidybyte.R
import com.sakshammittal.tidybyte.feature.settings.tips.PlayTipBilling
import com.sakshammittal.tidybyte.feature.settings.tips.TipJarViewModel
import com.sakshammittal.tidybyte.feature.settings.tips.TipProduct
import com.sakshammittal.tidybyte.feature.settings.tips.TipState
import com.sakshammittal.tidybyte.feature.settings.tips.Tips
import com.sakshammittal.tidybyte.core.data.prefs.AppSettings
import com.sakshammittal.tidybyte.core.data.prefs.PrefKeys
import com.sakshammittal.tidybyte.core.data.prefs.Preferences
import com.sakshammittal.tidybyte.core.designsystem.theme.Spacing
import com.sakshammittal.tidybyte.core.designsystem.theme.TidyTheme
import com.sakshammittal.tidybyte.core.media.api.AccessRepository
import com.sakshammittal.tidybyte.core.media.api.AccessState
import com.sakshammittal.tidybyte.core.media.api.BlurSensitivity
import com.sakshammittal.tidybyte.core.media.api.CategorySensitivity
import com.sakshammittal.tidybyte.core.media.api.MediaAccess
import com.sakshammittal.tidybyte.core.media.api.SwipeFilter
import com.sakshammittal.tidybyte.core.media.api.deckKey
import com.sakshammittal.tidybyte.feature.settings.review.StoreLinks
import com.sakshammittal.tidybyte.feature.settings.review.feedbackMail
import com.sakshammittal.tidybyte.feature.settings.review.shareMessage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import java.time.DayOfWeek
import java.time.format.TextStyle
import java.util.Locale
import kotlin.math.roundToInt

internal const val SETTINGS_LIST_TAG = "settings.list"

/** Matches `res/xml/locales_config.xml`, which `scripts/localization/build.mjs` writes. */
internal val LANGUAGE_TAGS = listOf(
    "en", "ar", "bn", "de", "es", "fr", "gu", "iw", "hi", "it", "ja", "kn", "ko", "ml", "mr", "pa", "pt-BR", "ru", "ta", "te", "zh-Hans",
)

/** The Settings tab (AND-40, PRD §6.1). Each row writes one [PrefKeys] key; see [SettingsViewModel]. */
@Composable
fun SettingsScreen(
    preferences: Preferences,
    access: AccessRepository,
    resetSwipeHistory: suspend () -> Unit,
    removeSavedScans: suspend () -> Unit,
    writeSnapshot: suspend () -> Unit,
    applyReminders: (Boolean, Int) -> Unit,
    appScope: CoroutineScope,
    onOpenSwipeGuide: () -> Unit,
    onOpenRecentlyDeleted: () -> Unit,
    onOpenGooglePhotos: (() -> Unit)?,
    onOpenLicenses: () -> Unit,
    videoPresets: List<PresetChoice>,
    photoPresets: List<PresetChoice>,
    movesQueued: Flow<Int> = flowOf(0),
) {
    val vm = viewModel {
        SettingsViewModel(preferences, access, resetSwipeHistory, removeSavedScans, writeSnapshot, applyReminders, appScope, movesQueued)
    }
    val queuedMoves by movesQueued.collectAsStateWithLifecycle(0)
    val settings by vm.settings.collectAsStateWithLifecycle()
    val permissions by vm.permissions.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val context = LocalContext.current
    val resources = LocalResources.current
    LaunchedEffect(vm) { vm.messages.collect { snackbar.showSnackbar(resources.getString(it.text)) } }
    val notifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        vm.reminderPermissionAnswered(granted)
    }
    val notificationsBlocked by vm.notificationsBlocked.collectAsStateWithLifecycle()
    // Checked once per visit. The intents need the <queries> entries in the manifest on API 30+.
    val rateAvailable = remember { StoreLinks.rateIntent(context.packageName) { it.isHandled(context) }.isHandled(context) }
    val feedbackAvailable = remember { feedbackMail(context).isHandled(context) }
    var language by remember { mutableStateOf(AppCompatDelegate.getApplicationLocales().toLanguageTags()) }
    val tipJar = viewModel { TipJarViewModel(PlayTipBilling(context.applicationContext)) }
    val tipState by tipJar.state.collectAsStateWithLifecycle()
    val tipProducts by tipJar.products.collectAsStateWithLifecycle()
    val activity = LocalActivity.current
    val tipScope = rememberCoroutineScope()
    LaunchedEffect(tipJar) { tipJar.load() }
    // Consumes a tip that finished while the app was away (a pending payment, or a purchase cut off by a kill).
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { tipScope.launch { tipJar.onResume() } }

    SettingsContent(
        actions = vm,
        settings = settings,
        access = permissions,
        language = language,
        videoPresets = videoPresets,
        photoPresets = photoPresets,
        queuedMoves = queuedMoves,
        notificationsBlocked = notificationsBlocked,
        rateAvailable = rateAvailable,
        feedbackAvailable = feedbackAvailable,
        onDismissNotificationsBlocked = vm::dismissNotificationsBlocked,
        onOpenNotificationSettings = {
            startSafely(context, Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName))
        },
        onOpenLicenses = onOpenLicenses,
        snackbar = snackbar,
        onLanguage = { tag ->
            // Empty = Automatic: the system locale again.
            AppCompatDelegate.setApplicationLocales(
                if (tag.isEmpty()) LocaleListCompat.getEmptyLocaleList() else LocaleListCompat.forLanguageTags(tag),
            )
            language = tag
        },
        onManagePermissions = {
            startSafely(context, Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)))
        },
        onManageMedia = {
            startSafely(context, Intent(Settings.ACTION_REQUEST_MANAGE_MEDIA, Uri.fromParts("package", context.packageName, null)))
        },
        onReminderToggle = { enabled ->
            // Android 13+ asks first. A denial keeps the toggle off and shows why (iOS SettingsView:384-402).
            if (enabled && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !permissions.canNotify) {
                notifications.launch(Manifest.permission.POST_NOTIFICATIONS)
            } else {
                vm.setReminders(enabled)
            }
        },
        onOpenSwipeGuide = onOpenSwipeGuide,
        onOpenRecentlyDeleted = onOpenRecentlyDeleted,
        onOpenGooglePhotos = onOpenGooglePhotos,
        onRate = { startSafely(context, StoreLinks.rateIntent(BuildConfig.APPLICATION_ID) { it.resolveActivity(context.packageManager) != null }) },
        onShare = { startSafely(context, StoreLinks.shareIntent(shareMessage(context))) },
        onFeedback = { startSafely(context, feedbackMail(context)) },
        tipState = tipState,
        tipProducts = tipProducts,
        onTip = { productId -> if (activity != null) tipScope.launch { tipJar.purchase(activity, productId) } },
    )
}

/** Whether an app on this device takes this intent. Needs the manifest `<queries>` entries on API 30+. */
private fun Intent.isHandled(context: Context): Boolean = resolveActivity(context.packageManager) != null

/** Opens [intent], or does nothing when no app takes it (for example, no mail app). */
private fun startSafely(context: Context, intent: Intent) {
    runCatching { context.startActivity(intent) }
}

private enum class SettingDialog { Language, Appearance, DefaultFilter, Blur, Category, VideoPreset, PhotoPreset, ReminderDay, ResetSwipe, ClearScans }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsContent(
    actions: SettingsActions,
    settings: AppSettings,
    access: AccessState,
    language: String,
    snackbar: SnackbarHostState,
    onLanguage: (String) -> Unit,
    onManagePermissions: () -> Unit,
    onManageMedia: () -> Unit,
    onReminderToggle: (Boolean) -> Unit,
    onOpenSwipeGuide: () -> Unit,
    onOpenRecentlyDeleted: () -> Unit,
    onOpenGooglePhotos: (() -> Unit)?,
    videoPresets: List<PresetChoice>,
    photoPresets: List<PresetChoice>,
    notificationsBlocked: Boolean,
    rateAvailable: Boolean,
    feedbackAvailable: Boolean,
    onDismissNotificationsBlocked: () -> Unit,
    onOpenNotificationSettings: () -> Unit,
    onOpenLicenses: () -> Unit,
    onRate: () -> Unit,
    onShare: () -> Unit,
    onFeedback: () -> Unit,
    modifier: Modifier = Modifier,
    tipState: TipState = TipState.Unavailable,
    tipProducts: List<TipProduct> = emptyList(),
    onTip: (String) -> Unit = {},
    googleFlavor: Boolean = BuildConfig.FLAVOR == "google",
    queuedMoves: Int = 0,
) {
    var dialog by rememberSaveable { mutableStateOf<SettingDialog?>(null) }
    Scaffold(
        modifier = modifier,
        topBar = { TopAppBar(title = { Text(stringResource(R.string.settings)) }) },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        LazyColumn(Modifier.padding(padding).testTag(SETTINGS_LIST_TAG)) {
            item { LinkRow(R.drawable.ic_gesture, R.string.swipe_guide, onOpenSwipeGuide) }
            item { LinkRow(R.drawable.ic_delete, R.string.platform_recently_deleted, onOpenRecentlyDeleted) }
            if (onOpenGooglePhotos != null) {
                item { LinkRow(R.drawable.ic_photo_library, R.string.google_photos, onOpenGooglePhotos) }
            }

            item { Header(R.string.permissions) }
            item {
                SettingRow(
                    title = stringResource(R.string.settings_photos_and_videos),
                    value = stringResource(accessLabel(access.media)),
                    onClick = onManagePermissions,
                )
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                item {
                    SettingRow(
                        title = stringResource(R.string.settings_media_management),
                        value = stringResource(
                            if (access.canManageMedia) R.string.settings_media_allowed else R.string.settings_media_not_allowed,
                        ),
                        onClick = onManageMedia,
                        supporting = stringResource(R.string.settings_media_management_text),
                    )
                }
            }
            item {
                Note(
                    stringResource(
                        if (googleFlavor) R.string.settings_privacy_google else R.string.settings_privacy_standard,
                    ),
                )
            }

            item { Header(R.string.settings_section_general) }
            item {
                SettingRow(
                    title = stringResource(R.string.language),
                    value = languageLabel(language),
                    onClick = { dialog = SettingDialog.Language },
                )
            }
            item {
                SettingRow(
                    title = stringResource(R.string.appearance),
                    value = stringResource(appearanceLabel(settings.appAppearancePreference)),
                    onClick = { dialog = SettingDialog.Appearance },
                )
            }
            item {
                ToggleRow(
                    title = stringResource(R.string.haptics),
                    checked = settings.hapticsEnabled,
                    supporting = stringResource(R.string.settings_haptics_text),
                    onChange = { actions.write(PrefKeys.hapticsEnabled, it) },
                )
            }

            item { Header(R.string.settings_section_swipe) }
            item {
                SettingRow(
                    title = stringResource(R.string.default_filter),
                    value = stringResource(filterLabel(settings.defaultSwipeFilter)),
                    onClick = { dialog = SettingDialog.DefaultFilter },
                )
            }
            item {
                ToggleRow(
                    title = stringResource(R.string.reduce_swipe_motion),
                    checked = settings.reduceSwipeMotion == true,
                    supporting = stringResource(R.string.settings_reduce_motion_text),
                    onChange = { actions.write(PrefKeys.reduceSwipeMotion, it) },
                )
            }

            item { Header(R.string.settings_section_cleanup) }
            item {
                SliderRow(
                    title = stringResource(R.string.similar_photo_time_window),
                    value = settings.similarPhotoTimeWindow.toFloat(),
                    range = 1f..60f,
                    steps = 58,
                    label = { stringResource(R.string.settings_seconds, it.roundToInt()) },
                    onCommit = { actions.write(PrefKeys.similarPhotoTimeWindow, it.toDouble()) },
                )
            }
            item {
                SettingRow(
                    title = stringResource(R.string.blur_detection_sensitivity),
                    value = stringResource(blurLabel(settings.blurSensitivity)),
                    onClick = { dialog = SettingDialog.Blur },
                )
            }
            item {
                SettingRow(
                    title = stringResource(R.string.smart_category_sensitivity),
                    value = stringResource(categoryLabel(settings.smartCategorySensitivity)),
                    onClick = { dialog = SettingDialog.Category },
                )
            }
            item {
                SliderRow(
                    title = stringResource(R.string.large_file_threshold),
                    value = settings.largeFileThresholdMB.toFloat(),
                    range = 5f..500f,
                    steps = 98,
                    label = { stringResource(R.string.settings_megabytes, it.roundToInt()) },
                    onCommit = { actions.setLargeFileThreshold(it.toDouble()) },
                )
            }
            item { Note(stringResource(R.string.settings_cleanup_text)) }

            item { Header(R.string.video_compression) }
            item {
                SettingRow(
                    title = stringResource(R.string.default_preset),
                    value = stringResource(videoPresets.current(settings.defaultCompressionPreset).label),
                    onClick = { dialog = SettingDialog.VideoPreset },
                )
            }
            item { Header(R.string.photo_compression) }
            item {
                SettingRow(
                    title = stringResource(R.string.default_preset),
                    value = stringResource(photoPresets.current(settings.defaultPhotoCompressionPreset).label),
                    onClick = { dialog = SettingDialog.PhotoPreset },
                )
            }
            item {
                ToggleRow(
                    title = stringResource(R.string.delete_originals_after_compressing),
                    checked = settings.deletePhotoOriginalsAfterCompression,
                    onChange = { actions.write(PrefKeys.deletePhotoOriginalsAfterCompression, it) },
                )
            }

            item { Header(R.string.reminders) }
            item {
                ToggleRow(
                    title = stringResource(R.string.cleanup_reminders),
                    checked = settings.cleanupRemindersEnabled,
                    supporting = stringResource(
                        if (settings.cleanupRemindersEnabled && !access.canNotify) {
                            R.string.settings_reminders_blocked
                        } else {
                            R.string.settings_reminders_text
                        },
                    ),
                    onChange = onReminderToggle,
                )
            }
            if (settings.cleanupRemindersEnabled && !access.canNotify) {
                item {
                    SettingRow(
                        title = stringResource(R.string.settings_open_notification_settings),
                        value = null,
                        onClick = onOpenNotificationSettings,
                    )
                }
            }
            if (settings.cleanupRemindersEnabled) {
                item {
                    SettingRow(
                        title = stringResource(R.string.reminder_day),
                        value = dayLabel(settings.reminderWeekday),
                        onClick = { dialog = SettingDialog.ReminderDay },
                    )
                }
            }

            item { Header(R.string.settings_section_data) }
            item {
                // A reset would bring an item with a queued move back into Not Swiped Yet (PRD §2.8, §6.1).
                SettingRow(
                    title = stringResource(R.string.reset_swipe_sessions),
                    value = null,
                    onClick = { dialog = SettingDialog.ResetSwipe },
                    supporting = if (queuedMoves > 0) pluralStringResource(R.plurals.access_n_moves_waiting, queuedMoves, queuedMoves) else null,
                    enabled = queuedMoves == 0,
                )
            }
            item {
                SettingRow(
                    title = stringResource(R.string.clear_saved_scans),
                    value = null,
                    onClick = { dialog = SettingDialog.ClearScans },
                )
            }

            item { Header(R.string.feedback) }
            if (feedbackAvailable) {
                item { SettingRow(title = stringResource(R.string.settings_send_feedback), value = null, onClick = onFeedback) }
            }
            if (rateAvailable) {
                item { SettingRow(title = stringResource(R.string.settings_rate), value = null, onClick = onRate) }
            }
            item { SettingRow(title = stringResource(R.string.share_tidybyte), value = null, onClick = onShare) }

            item { Header(R.string.buy_me_a_coffee) }
            items(tipProducts.size) { index ->
                val tip = tipProducts[index]
                SettingRow(
                    title = stringResource(Tips.name(tip.id)),
                    value = tip.price,
                    onClick = { onTip(tip.id) },
                    enabled = tipState !is TipState.Purchasing,
                )
            }
            tipMessage(tipState)?.let { message ->
                item {
                    Text(
                        stringResource(message),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    )
                }
            }

            item { Header(R.string.about) }
            item { SettingRow(title = stringResource(R.string.version), value = BuildConfig.VERSION_NAME, onClick = null) }
            item { SettingRow(title = stringResource(R.string.build), value = BuildConfig.VERSION_CODE.toString(), onClick = null) }
            item { SettingRow(title = stringResource(R.string.settings_open_source_licenses), value = null, onClick = onOpenLicenses) }
        }
    }

    if (notificationsBlocked) {
        AlertDialog(
            onDismissRequest = onDismissNotificationsBlocked,
            title = { Text(stringResource(R.string.settings_notifications_disabled_title)) },
            text = { Text(stringResource(R.string.settings_notifications_disabled_text)) },
            confirmButton = {
                TextButton(onClick = {
                    onDismissNotificationsBlocked()
                    onOpenNotificationSettings()
                }) { Text(stringResource(R.string.settings_open_notification_settings)) }
            },
            dismissButton = { TextButton(onClick = onDismissNotificationsBlocked) { Text(stringResource(R.string.cancel)) } },
        )
    }

    when (dialog) {
        SettingDialog.Language -> ChoiceDialog(
            title = stringResource(R.string.language),
            options = listOf("" to stringResource(R.string.automatic)) + LANGUAGE_TAGS.map { it to nativeName(it) },
            selected = languageOption(language),
            onSelect = onLanguage,
            onDismiss = { dialog = null },
        )
        SettingDialog.Appearance -> ChoiceDialog(
            title = stringResource(R.string.appearance),
            options = listOf("system", "light", "dark").map { it to stringResource(appearanceLabel(it)) },
            selected = settings.appAppearancePreference,
            onSelect = { actions.write(PrefKeys.appAppearancePreference, it) },
            onDismiss = { dialog = null },
        )
        SettingDialog.DefaultFilter -> ChoiceDialog(
            title = stringResource(R.string.default_filter),
            options = listOf(SwipeFilter.NotSwipedYet, SwipeFilter.AllMedia, SwipeFilter.NotInAnyAlbum)
                .map { it.deckKey!! to stringResource(filterLabel(it)) },
            selected = settings.defaultSwipeFilter.deckKey.orEmpty(),
            onSelect = { actions.write(PrefKeys.defaultSwipeFilter, it) },
            onDismiss = { dialog = null },
        )
        SettingDialog.Blur -> ChoiceDialog(
            title = stringResource(R.string.blur_detection_sensitivity),
            options = BlurSensitivity.entries.map { it.name to stringResource(blurLabel(it)) },
            selected = settings.blurSensitivity.name,
            onSelect = { actions.write(PrefKeys.blurSensitivity, it) },
            onDismiss = { dialog = null },
        )
        SettingDialog.Category -> ChoiceDialog(
            title = stringResource(R.string.smart_category_sensitivity),
            options = CategorySensitivity.entries.map { it.name to stringResource(categoryLabel(it)) },
            selected = settings.smartCategorySensitivity.name,
            onSelect = { actions.write(PrefKeys.smartCategorySensitivity, it) },
            onDismiss = { dialog = null },
        )
        SettingDialog.VideoPreset -> ChoiceDialog(
            title = stringResource(R.string.video_compression),
            options = videoPresets.map { it.id to stringResource(it.label) },
            selected = videoPresets.current(settings.defaultCompressionPreset).id,
            onSelect = { actions.write(PrefKeys.defaultCompressionPreset, it) },
            onDismiss = { dialog = null },
        )
        SettingDialog.PhotoPreset -> ChoiceDialog(
            title = stringResource(R.string.photo_compression),
            options = photoPresets.map { it.id to stringResource(it.label) },
            selected = photoPresets.current(settings.defaultPhotoCompressionPreset).id,
            onSelect = { actions.write(PrefKeys.defaultPhotoCompressionPreset, it) },
            onDismiss = { dialog = null },
        )
        SettingDialog.ReminderDay -> ChoiceDialog(
            title = stringResource(R.string.reminder_day),
            options = (1..7).map { it.toString() to dayLabel(it) },
            selected = settings.reminderWeekday.toString(),
            onSelect = { actions.setReminderDay(it.toInt()) },
            onDismiss = { dialog = null },
        )
        SettingDialog.ResetSwipe -> ConfirmDialog(
            title = stringResource(R.string.reset_swipe_sessions),
            text = stringResource(R.string.settings_reset_swipe_text),
            confirm = stringResource(R.string.reset),
            onConfirm = { actions.resetSwipeSessions() },
            onDismiss = { dialog = null },
        )
        SettingDialog.ClearScans -> ConfirmDialog(
            title = stringResource(R.string.clear_saved_scans),
            text = stringResource(R.string.settings_clear_scans_text),
            confirm = stringResource(R.string.clear),
            onConfirm = { actions.clearSavedScans() },
            onDismiss = { dialog = null },
        )
        null -> Unit
    }
}

@Composable
private fun Header(title: Int) {
    Text(
        stringResource(title),
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = Spacing.lg, end = Spacing.lg, top = Spacing.xl, bottom = Spacing.xs),
    )
}

@Composable
private fun Note(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = Spacing.lg, vertical = Spacing.sm),
    )
}

@Composable
private fun LinkRow(icon: Int, title: Int, onClick: () -> Unit) {
    ListItem(
        modifier = Modifier.clickable(role = Role.Button, onClick = onClick),
        leadingContent = { Icon(painterResource(icon), contentDescription = null) },
        trailingContent = { Icon(painterResource(R.drawable.ic_chevron_right), contentDescription = null) },
        headlineContent = { Text(stringResource(title)) },
    )
}

@Composable
private fun SettingRow(title: String, value: String?, onClick: (() -> Unit)?, supporting: String? = null, enabled: Boolean = true) {
    val text = listOfNotNull(value, supporting).joinToString("\n")
    val colors = if (enabled) {
        ListItemDefaults.colors()
    } else {
        val disabled = MaterialTheme.colorScheme.onSurface.copy(alpha = DISABLED_ALPHA)
        ListItemDefaults.colors(headlineColor = disabled, supportingColor = disabled)
    }
    ListItem(
        headlineContent = { Text(title) },
        supportingContent = if (text.isNotEmpty()) ({ Text(text) }) else null,
        colors = colors,
        modifier = if (onClick != null) Modifier.clickable(enabled = enabled, role = Role.Button, onClick = onClick) else Modifier,
    )
}

/** The line under the tips for [state], or null when there is nothing to say. */
@StringRes
private fun tipMessage(state: TipState): Int? = when (state) {
    TipState.Thanked -> R.string.thank_you_for_the_coffee
    TipState.Pending -> R.string.purchase_pending_approval
    TipState.Failed -> R.string.the_purchase_did_not_complete_try_again
    TipState.Unavailable -> R.string.tips_are_not_available_right_now
    TipState.Loading, TipState.Ready, is TipState.Purchasing -> null
}

/** Material's disabled content alpha. */
private const val DISABLED_ALPHA = 0.38f

@Composable
private fun ToggleRow(title: String, checked: Boolean, onChange: (Boolean) -> Unit, supporting: String? = null) {
    ListItem(
        headlineContent = { Text(title) },
        supportingContent = if (supporting != null) ({ Text(supporting) }) else null,
        trailingContent = { Switch(checked = checked, onCheckedChange = null) },
        modifier = Modifier.toggleable(value = checked, role = Role.Switch, onValueChange = onChange),
    )
}

@Composable
private fun SliderRow(
    title: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    steps: Int,
    label: @Composable (Float) -> String,
    onCommit: (Float) -> Unit,
) {
    var draft by remember(value) { mutableFloatStateOf(value) }
    Column(Modifier.padding(horizontal = Spacing.lg, vertical = Spacing.sm)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(label(draft), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Slider(
            value = draft,
            onValueChange = { draft = it },
            valueRange = range,
            steps = steps,
            onValueChangeFinished = { onCommit(draft) },
        )
    }
}

/** A list of radio options. Picking one saves it and closes the dialog. */
@Composable
private fun ChoiceDialog(
    title: String,
    options: List<Pair<String, String>>,
    selected: String,
    onSelect: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            // The language list is taller than a phone dialog.
            Column(Modifier.verticalScroll(rememberScrollState())) {
                options.forEach { (value, label) ->
                    ListItem(
                        headlineContent = { Text(label) },
                        leadingContent = { RadioButton(selected = value == selected, onClick = null) },
                        modifier = Modifier.clickable(role = Role.RadioButton) {
                            onSelect(value)
                            onDismiss()
                        },
                    )
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
private fun ConfirmDialog(title: String, text: String, confirm: String, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { Text(text) },
        confirmButton = {
            TextButton(onClick = {
                onConfirm()
                onDismiss()
            }) { Text(confirm, color = MaterialTheme.colorScheme.error) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

private fun accessLabel(media: MediaAccess): Int = when (media) {
    MediaAccess.Full -> R.string.settings_access_full
    MediaAccess.Partial -> R.string.settings_access_limited
    else -> R.string.settings_access_none
}

private fun appearanceLabel(id: String): Int = when (id) {
    "light" -> R.string.light
    "dark" -> R.string.dark
    else -> R.string.settings_appearance_system
}

private fun filterLabel(filter: SwipeFilter): Int = when (filter) {
    SwipeFilter.AllMedia -> R.string.all_media
    SwipeFilter.NotInAnyAlbum -> R.string.settings_not_in_any_album
    else -> R.string.not_swiped_yet
}

private fun blurLabel(sensitivity: BlurSensitivity): Int = when (sensitivity) {
    BlurSensitivity.Low -> R.string.low
    BlurSensitivity.Medium -> R.string.medium
    BlurSensitivity.High -> R.string.high
}

private fun categoryLabel(sensitivity: CategorySensitivity): Int = when (sensitivity) {
    CategorySensitivity.Strict -> R.string.strict
    CategorySensitivity.Balanced -> R.string.balanced
    CategorySensitivity.Broad -> R.string.broad
}

/** A compression preset as Settings lists it. The app layer reads the feature's preset and passes it in. */
data class PresetChoice(val id: String, @param:StringRes val label: Int)

/** The preset a stored id names. An unknown id falls back to the first preset, as `VideoPreset.of` does. */
private fun List<PresetChoice>.current(id: String?): PresetChoice = firstOrNull { it.id == id } ?: first()

/** The language's own name, as the language picker shows it, for example "Deutsch". */
private fun nativeName(tag: String): String = Locale.forLanguageTag(tag).let { it.getDisplayName(it) }

@Composable
private fun languageLabel(tag: String): String = if (tag.isEmpty()) stringResource(R.string.automatic) else nativeName(tag)

/**
 * The [LANGUAGE_TAGS] entry for the stored [tag], or [tag] itself. The platform reads Hebrew back as "he", but the
 * resources and the list use "iw".
 */
internal fun languageOption(tag: String): String =
    LANGUAGE_TAGS.firstOrNull { Locale.forLanguageTag(it).toLanguageTag() == Locale.forLanguageTag(tag).toLanguageTag() } ?: tag

private fun dayLabel(isoDay: Int): String = DayOfWeek.of(isoDay).getDisplayName(TextStyle.FULL, Locale.getDefault())

@Preview(showBackground = true)
@Composable
private fun SettingsPreview() {
    TidyTheme {
        SettingsContent(
            actions = PreviewActions,
            settings = AppSettings(),
            access = AccessState(MediaAccess.Full, canManageMedia = false, canNotify = true),
            language = "",
            snackbar = remember { SnackbarHostState() },
            onLanguage = {},
            onManagePermissions = {},
            onManageMedia = {},
            onReminderToggle = {},
            onOpenSwipeGuide = {},
            onOpenRecentlyDeleted = {},
            onOpenGooglePhotos = null,
            videoPresets = listOf(
                PresetChoice("1080p", R.string.cleanup_preset_1080p),
                PresetChoice("720p", R.string.cleanup_preset_720p),
                PresetChoice("480p", R.string.cleanup_preset_480p),
            ),
            photoPresets = listOf(
                PresetChoice("high", R.string.high_quality),
                PresetChoice("balanced", R.string.balanced),
                PresetChoice("space", R.string.space_saver),
            ),
            notificationsBlocked = false,
            rateAvailable = true,
            feedbackAvailable = true,
            onDismissNotificationsBlocked = {},
            onOpenNotificationSettings = {},
            onOpenLicenses = {},
            onRate = {},
            onShare = {},
            onFeedback = {},
            googleFlavor = false,
        )
    }
}

/** A no-op [SettingsActions] for previews. */
internal object PreviewActions : SettingsActions {
    override fun <T> write(key: androidx.datastore.preferences.core.Preferences.Key<T>, value: T) = Unit
    override fun setLargeFileThreshold(megabytes: Double) = Unit
    override fun setReminders(enabled: Boolean) = Unit
    override fun setReminderDay(day: Int) = Unit
    override fun reminderPermissionAnswered(granted: Boolean) = Unit
    override fun dismissNotificationsBlocked() = Unit
    override fun resetSwipeSessions() = Unit
    override fun clearSavedScans() = Unit
}
