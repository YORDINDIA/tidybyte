package com.sakshammittal.tidybyte.feature.googlephotos

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.sakshammittal.tidybyte.R
import com.sakshammittal.tidybyte.core.designsystem.component.PhotoStack
import com.sakshammittal.tidybyte.core.designsystem.component.SummaryPanel
import com.sakshammittal.tidybyte.core.designsystem.component.ToolScaffold
import com.sakshammittal.tidybyte.core.designsystem.component.ToolState
import com.sakshammittal.tidybyte.core.designsystem.theme.Spacing
import com.sakshammittal.tidybyte.core.designsystem.theme.TidyTheme
import com.sakshammittal.tidybyte.core.platform.Formatters
import com.sakshammittal.tidybyte.feature.googlephotos.api.CloudItem
import com.sakshammittal.tidybyte.feature.googlephotos.api.StorageQuota

private const val GOOGLE_PHOTOS_WEB = "https://photos.google.com/"

/** The Google Photos screen with its own app bar. The wiring creates [viewModel] only when a backend exists. */
@Composable
fun GooglePhotosScreen(viewModel: GooglePhotosViewModel, onBack: () -> Unit, modifier: Modifier = Modifier) {
    val (state, actions) = rememberGooglePhotos(viewModel)
    GooglePhotosContent(state = state, onBack = onBack, actions = actions, modifier = modifier)
}

/** The same screen without an app bar, for the media source gate inside Cleanup and Storage. */
@Composable
fun GooglePhotosBodyScreen(viewModel: GooglePhotosViewModel, modifier: Modifier = Modifier) {
    val (state, actions) = rememberGooglePhotos(viewModel)
    GooglePhotosBody(state = state, actions = actions, modifier = modifier)
}

@Composable
private fun rememberGooglePhotos(viewModel: GooglePhotosViewModel): Pair<GooglePhotosState, GooglePhotosActions> {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val consent = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) {
        viewModel.onConsentResult(it.data)
    }
    LaunchedEffect(state.consent) {
        val sender = state.consent ?: return@LaunchedEffect
        try {
            consent.launch(IntentSenderRequest.Builder(sender).build())
        } finally {
            viewModel.consentLaunched()
        }
    }
    val actions = GooglePhotosActions(
        signIn = viewModel::signIn,
        signOut = viewModel::signOut,
        pick = viewModel::pickAndScan,
        cancelPick = viewModel::cancelPick,
        retry = viewModel::retry,
        loadQuota = viewModel::loadQuota,
        toggle = viewModel::toggle,
        selectAll = viewModel::selectAll,
        selectExtras = viewModel::selectExtras,
        markSelectedDone = viewModel::markSelectedDone,
        openGooglePhotos = { openGooglePhotos(context) },
        copyFilename = { copyFilename(context, it) },
    )
    return state to actions
}

/** The screen's actions. The defaults do nothing, which is what previews and renders need. */
data class GooglePhotosActions(
    val signIn: () -> Unit = {},
    val signOut: () -> Unit = {},
    val pick: () -> Unit = {},
    val cancelPick: () -> Unit = {},
    val retry: () -> Unit = {},
    val loadQuota: () -> Unit = {},
    val toggle: (String) -> Unit = {},
    val selectAll: (List<String>) -> Unit = {},
    val selectExtras: () -> Unit = {},
    val markSelectedDone: () -> Unit = {},
    val openGooglePhotos: () -> Unit = {},
    val copyFilename: (String) -> Unit = {},
)

/** The pure screen with an app bar: every state renders from [state] alone, so tests and previews need no view model. */
@Composable
fun GooglePhotosContent(
    state: GooglePhotosState,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    actions: GooglePhotosActions = GooglePhotosActions(),
) {
    // GooglePhotosBody picks its own state, so the scaffold only provides the app bar.
    ToolScaffold(
        title = stringResource(R.string.google_photos),
        state = ToolState.Idle,
        onBack = onBack,
        modifier = modifier,
        idle = { GooglePhotosBody(state, actions) },
    )
}

private fun toolStateOf(state: GooglePhotosState, shown: Shown?): ToolState =
    when {
        state.phase != GooglePhotosPhase.Idle -> ToolState.Scanning
        !state.signedIn || shown == null -> ToolState.Idle
        shown.isEmpty -> ToolState.Empty
        else -> ToolState.Results
    }

/** The screen content without an app bar: the states, the selection bar and the review sheet. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GooglePhotosBody(state: GooglePhotosState, actions: GooglePhotosActions, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val shown = remember(state.result, state.hidden) { state.result?.let { Shown(it, state.hidden) } }
    val toolState = toolStateOf(state, shown)
    var showReview by rememberSaveable { mutableStateOf(false) }
    val selectedBytes = state.result?.let { result -> state.selected.sumOf { result.sizes[it] ?: 0L } } ?: 0L

    Column(modifier.fillMaxSize()) {
        Box(Modifier.weight(1f)) {
            when {
                toolState == ToolState.Idle -> if (!state.signedIn) SignedOut(state, actions) else PickStart(state, actions)
                toolState == ToolState.Scanning -> Scanning(state, actions)
                toolState == ToolState.Empty -> Column(Modifier.fillMaxSize().padding(Spacing.xl), horizontalAlignment = Alignment.CenterHorizontally) {
                    Quota(state, actions)
                    Notice(state.notice, actions.retry)
                    Text(
                        stringResource(R.string.nothing_to_clean_in_the_n_items_you_picked, state.result?.items?.size ?: 0),
                        style = MaterialTheme.typography.bodyLarge,
                    )
                    TextButton(onClick = actions.pick) { Text(stringResource(R.string.pick_again)) }
                }
                shown != null -> Results(state, shown, actions)
            }
        }
        if (toolState == ToolState.Results && state.selected.isNotEmpty()) {
            Row(
                Modifier.fillMaxWidth().padding(Spacing.lg),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    stringResource(
                        R.string.googlephotos_selected,
                        state.selected.size,
                        Formatters.fileSize(context, selectedBytes),
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                )
                Button(onClick = { showReview = true }) { Text(stringResource(R.string.review)) }
            }
        }
    }

    if (showReview && state.result != null) {
        ReviewSheet(
            state = state,
            actions = actions,
            onDismiss = { showReview = false },
            onMarkDone = {
                actions.markSelectedDone()
                showReview = false
            },
        )
    }
}

@Composable
private fun SignedOut(state: GooglePhotosState, actions: GooglePhotosActions) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(Spacing.xl),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        PhotoStack(width = 144.dp)
        Spacer(Modifier.height(Spacing.lg))
        Text(stringResource(R.string.google_photos), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(Spacing.sm))
        Text(
            stringResource(R.string.sign_in_pick_the_photos_and_videos_to_check_and_tidybyte_fin),
            style = MaterialTheme.typography.bodyLarge,
            textAlign = TextAlign.Center,
            modifier = Modifier.widthIn(max = 480.dp),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(Spacing.lg))
        Button(onClick = actions.signIn, modifier = Modifier.widthIn(max = 440.dp).fillMaxWidth().heightIn(min = 52.dp)) { Text(stringResource(R.string.sign_in_with_google)) }
        Notice(state.notice, actions.retry)
    }
}

@Composable
private fun PickStart(state: GooglePhotosState, actions: GooglePhotosActions) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(Spacing.xl)) {
        Quota(state, actions)
        Notice(state.notice, actions.retry)
        Spacer(Modifier.height(Spacing.lg))
        Text(stringResource(R.string.googlephotos_pick_intro), style = MaterialTheme.typography.bodyLarge)
        Spacer(Modifier.height(Spacing.lg))
        Button(onClick = actions.pick, modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)) { Text(stringResource(R.string.pick_photos_to_scan)) }
    }
}

@Composable
private fun Scanning(state: GooglePhotosState, actions: GooglePhotosActions) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(Spacing.xl),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        when (val phase = state.phase) {
            GooglePhotosPhase.WaitingForPick -> {
                Text(stringResource(R.string.googlephotos_waiting_for_pick), style = MaterialTheme.typography.bodyLarge)
                Spacer(Modifier.height(Spacing.lg))
                TextButton(onClick = actions.cancelPick) { Text(stringResource(R.string.cancel)) }
            }
            is GooglePhotosPhase.Scanning -> {
                Text(stringResource(R.string.scanning), style = MaterialTheme.typography.bodyLarge)
                Spacer(Modifier.height(Spacing.lg))
                LinearProgressIndicator(progress = { phase.progress }, modifier = Modifier.fillMaxWidth())
            }
            GooglePhotosPhase.Idle -> Unit
        }
    }
}

@Composable
private fun Results(state: GooglePhotosState, shown: Shown, actions: GooglePhotosActions) {
    LazyColumn(Modifier.fillMaxSize().padding(horizontal = Spacing.lg), contentPadding = androidx.compose.foundation.layout.PaddingValues(vertical = Spacing.lg)) {
        item { Quota(state, actions) }
        item { Notice(state.notice, actions.retry) }
        item {
            Row(
                Modifier.fillMaxWidth().padding(vertical = Spacing.sm),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    stringResource(R.string.googlephotos_recoverable, Formatters.fileSize(LocalContext.current, shown.recoverable)),
                    style = MaterialTheme.typography.titleMedium,
                )
                TextButton(onClick = actions.pick) { Text(stringResource(R.string.pick_again)) }
            }
            TextButton(onClick = actions.selectExtras) { Text(stringResource(R.string.select_extras)) }
        }
        section(R.string.duplicates, shown.duplicates.flatten(), shown.duplicates.map { it.first() }.toSet(), state, actions)
        section(R.string.similar, shown.similar.flatten(), shown.similar.map { it.first() }.toSet(), state, actions)
        section(R.string.blurry, shown.blurry, emptySet(), state, actions)
        section(R.string.screenshots, shown.screenshots, emptySet(), state, actions)
        section(R.string.large_videos, shown.largeVideos, emptySet(), state, actions)
    }
}

private fun androidx.compose.foundation.lazy.LazyListScope.section(
    title: Int,
    ids: List<String>,
    keep: Set<String>,
    state: GooglePhotosState,
    actions: GooglePhotosActions,
) {
    if (ids.isEmpty()) return
    item(key = "header-$title") {
        Row(
            Modifier.fillMaxWidth().padding(top = Spacing.lg),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(stringResource(title), style = MaterialTheme.typography.titleSmall)
            // A group's keeper is never selected (SAFE-06): Select All on a group section selects its extras.
            TextButton(onClick = { actions.selectAll(ids.filterNot { it in keep }) }) { Text(stringResource(R.string.select_all)) }
        }
    }
    items(ids, key = { "$title-$it" }) { id ->
        val item = state.result?.items?.get(id)
        ItemRow(
            name = item?.filename ?: id,
            size = state.result?.sizes?.get(id),
            selected = id in state.selected,
            keep = id in keep,
            onClick = { actions.toggle(id) },
        )
        HorizontalDivider()
    }
}

@Composable
private fun ItemRow(name: String, size: Long?, selected: Boolean, keep: Boolean, onClick: () -> Unit) {
    val context = LocalContext.current
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = Spacing.sm),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(checked = selected, onCheckedChange = null)
        Spacer(Modifier.width(Spacing.sm))
        Column(Modifier.weight(1f)) {
            Text(name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                size?.let { Formatters.fileSize(context, it) } ?: stringResource(R.string.googlephotos_size_unknown),
                style = MaterialTheme.typography.bodySmall,
            )
        }
        if (keep) {
            Spacer(Modifier.width(Spacing.sm))
            Text(stringResource(R.string.keep_2), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
        }
    }
}

@Composable
private fun Quota(state: GooglePhotosState, actions: GooglePhotosActions) {
    val context = LocalContext.current
    SummaryPanel {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
            Text(stringResource(R.string.google_account_storage), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
            TextButton(onClick = actions.signOut) { Text(stringResource(R.string.sign_out)) }
        }
        val quota: StorageQuota? = state.quota
        when {
            quota != null -> {
                quota.limit?.let {
                    Text(
                        stringResource(R.string.googlephotos_quota_used, Formatters.fileSize(context, quota.usage), Formatters.fileSize(context, it)),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
                Text(
                    stringResource(
                        R.string.photos_gmail_x_drive_x,
                        Formatters.fileSize(context, quota.photosAndGmail),
                        Formatters.fileSize(context, quota.usageInDrive),
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            state.quotaLoading -> Text(stringResource(R.string.googlephotos_quota_loading), style = MaterialTheme.typography.bodyMedium)
            state.quotaFailed -> {
                Text(stringResource(R.string.unable_to_load_quota), style = MaterialTheme.typography.bodyMedium)
                TextButton(onClick = actions.loadQuota) { Text(stringResource(R.string.try_again)) }
            }
        }
    }
}

@Composable
private fun Notice(notice: GooglePhotosNotice?, retry: () -> Unit) {
    if (notice == null) return
    Column(Modifier.fillMaxWidth().padding(vertical = Spacing.sm)) {
        Text(
            stringResource(notice.messageRes()),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.error,
        )
        TextButton(onClick = retry) { Text(stringResource(R.string.try_again)) }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ReviewSheet(state: GooglePhotosState, actions: GooglePhotosActions, onDismiss: () -> Unit, onMarkDone: () -> Unit) {
    val context = LocalContext.current
    val result = state.result ?: return
    val selected = state.selected.filter { it !in state.hidden }
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.fillMaxWidth().padding(horizontal = Spacing.lg)) {
            Text(stringResource(R.string.googlephotos_review_title), style = MaterialTheme.typography.titleLarge)
            Spacer(Modifier.height(Spacing.sm))
            Text(
                stringResource(R.string.google_does_not_let_other_apps_delete_from_google_photos_ope),
                style = MaterialTheme.typography.bodyMedium,
            )
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 360.dp)) {
                items(selected, key = { it }) { id ->
                    val name = result.items[id]?.filename ?: id
                    Row(Modifier.fillMaxWidth().padding(vertical = Spacing.xs), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(
                                result.sizes[id]?.let { Formatters.fileSize(context, it) } ?: stringResource(R.string.googlephotos_size_unknown),
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                        IconButton(onClick = { actions.copyFilename(name) }) {
                            Icon(painterResource(R.drawable.ic_content_copy), contentDescription = stringResource(R.string.googlephotos_copy_filename))
                        }
                    }
                }
            }
            Spacer(Modifier.height(Spacing.lg))
            Row(Modifier.fillMaxWidth().padding(bottom = Spacing.xl), horizontalArrangement = Arrangement.SpaceBetween) {
                TextButton(onClick = actions.openGooglePhotos) { Text(stringResource(R.string.open_google_photos)) }
                FilledTonalButton(onClick = onMarkDone) { Text(stringResource(R.string.mark_as_deleted)) }
            }
        }
    }
}

/**
 * Opens photos.google.com. The Google Photos app claims that link when it is installed, else a browser opens it. With
 * neither, nothing happens.
 */
internal fun openGooglePhotos(context: Context) {
    runCatching {
        context.startActivity(Intent(Intent.ACTION_VIEW, GOOGLE_PHOTOS_WEB.toUri()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}

private fun copyFilename(context: Context, name: String) {
    context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(name, name))
    Toast.makeText(context, R.string.googlephotos_filename_copied, Toast.LENGTH_SHORT).show()
}

private fun GooglePhotosNotice.messageRes(): Int = when (this) {
    GooglePhotosNotice.NoNetwork -> R.string.googlephotos_notice_no_network
    GooglePhotosNotice.SessionEnded -> R.string.your_google_session_ended_sign_in_again
    GooglePhotosNotice.PickerTimeout -> R.string.googlephotos_notice_picker_timeout
    GooglePhotosNotice.NoPickerLink -> R.string.google_did_not_return_a_picker_link
    GooglePhotosNotice.SignOutFailed -> R.string.couldn_t_sign_out_of_google_check_your_connection_and_try_ag
    GooglePhotosNotice.Failed -> R.string.googlephotos_notice_failed
}

/** The findings that the user has not hidden. Groups with one copy left are no longer groups. */
private class Shown(result: CloudScanResult, private val hidden: Set<String>) {
    private fun ids(list: List<String>) = list.filterNot { it in hidden }
    val duplicates = result.duplicateGroups.map { ids(it.itemIds) }.filter { it.size > 1 }
    val similar = result.similarGroups.map { ids(it.itemIds) }.filter { it.size > 1 }
    val blurry = ids(result.blurry)
    val screenshots = ids(result.screenshots)
    val largeVideos = ids(result.largeVideos)
    val recoverable = result.recoverableBytes(hidden)
    val isEmpty = duplicates.isEmpty() && similar.isEmpty() && blurry.isEmpty() && screenshots.isEmpty() && largeVideos.isEmpty()
}

private fun sampleItem(id: String, name: String, isVideo: Boolean = false) =
    CloudItem(id, isVideo, 1_767_323_045_123L, name, if (isVideo) "video/mp4" else "image/jpeg", 4032, 3024, "https://lh3/$id")

/** A signed-in state with findings in every category, for previews and renders. */
internal fun sampleGooglePhotosState(): GooglePhotosState {
    val items = listOf(
        sampleItem("a", "IMG_1042.jpg"),
        sampleItem("b", "IMG_1042 (1).jpg"),
        sampleItem("c", "IMG_2210.jpg"),
        sampleItem("d", "Screenshot_20260101.png"),
        sampleItem("e", "clip_0930.mp4", isVideo = true),
    )
    val result = CloudScanResult(
        items = items.associateBy { it.id },
        sizes = mapOf("a" to 4_200_000L, "b" to 3_100_000L, "c" to 2_400_000L, "d" to 800_000L, "e" to 62_000_000L),
        duplicateGroups = listOf(CloudGroup(listOf("a", "b"))),
        similarGroups = emptyList(),
        blurry = listOf("c"),
        screenshots = listOf("d"),
        largeVideos = listOf("e"),
    )
    return GooglePhotosState(
        signedIn = true,
        result = result,
        quota = StorageQuota(15_000_000_000L, 9_000_000_000L, 3_000_000_000L, 500_000_000L),
        selected = setOf("b"),
    )
}

@Preview(name = "Results", showBackground = true)
@Preview(name = "Results dark", showBackground = true, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Preview(name = "Results Arabic", showBackground = true, locale = "ar")
@Composable
private fun GooglePhotosResultsPreview() = TidyTheme {
    GooglePhotosContent(state = sampleGooglePhotosState(), onBack = {})
}

@Preview(name = "Signed out", showBackground = true)
@Preview(name = "Signed out dark", showBackground = true, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Preview(name = "Signed out Arabic", showBackground = true, locale = "ar")
@Composable
private fun GooglePhotosSignedOutPreview() = TidyTheme {
    GooglePhotosContent(state = GooglePhotosState(), onBack = {})
}
