package com.sakshammittal.tidybyte.feature.cleanup.common

import android.media.MediaCodecList
import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.sakshammittal.tidybyte.R
import com.sakshammittal.tidybyte.core.data.db.CompressionMediaType
import com.sakshammittal.tidybyte.core.data.db.CompressionOutcome
import com.sakshammittal.tidybyte.core.data.db.CompressionRecord
import com.sakshammittal.tidybyte.core.designsystem.component.LocalMediaChangesEnabled
import com.sakshammittal.tidybyte.core.designsystem.component.panelColor
import com.sakshammittal.tidybyte.core.designsystem.theme.Spacing
import com.sakshammittal.tidybyte.core.designsystem.theme.TidyTheme
import com.sakshammittal.tidybyte.core.media.api.MediaItem
import com.sakshammittal.tidybyte.core.platform.Formatters
import com.sakshammittal.tidybyte.core.work.compression.CompressionProgress
import com.sakshammittal.tidybyte.core.work.compression.CompressionProgress.Phase
import com.sakshammittal.tidybyte.core.work.compression.CompressionRunner
import com.sakshammittal.tidybyte.core.work.compression.Encoder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Why a compression row keeps its original. */
enum class KeepReason(@param:StringRes val text: Int) {
    BothVersions(R.string.original_kept_both_versions_in_your_library),
    NoSavings(R.string.no_savings_kept_original),
    CannotFit(R.string.can_t_reach_the_size_limit_kept_original),
    SizeUnknown(R.string.cleanup_size_unknown_skipped),
    AlreadyUnder(R.string.already_under_x),
}

/** A row of a compression tool (iOS `CompressionState`). */
sealed interface CompressionRow {
    data object Waiting : CompressionRow

    /** [fraction] null: not known. */
    data class Exporting(val fraction: Float?) : CompressionRow

    data object CopySaved : CompressionRow

    data object Completed : CompressionRow

    /** [limitBytes]: the size limit of [KeepReason.AlreadyUnder]. */
    data class KeptOriginal(val reason: KeepReason, val limitBytes: Long = 0) : CompressionRow

    data object Failed : CompressionRow

    companion object {
        /**
         * The rows from the runner's [progress] (null: idle or another media type) over [before], the rows the tool
         * settled before the start. [batch] are the keys the tool sent. [skipped] names the row of a `Skipped`
         * outcome; a key that is not in it is "No savings" (SAFE-10), a null value has no row (a stop, a removed copy).
         */
        fun of(
            progress: CompressionProgress?,
            batch: Set<String>,
            before: Map<String, CompressionRow>,
            skipped: Map<String, CompressionRow?>,
            fraction: Float? = null,
        ): Map<String, CompressionRow> {
            val rows = HashMap(before)
            if (progress == null) return rows
            if (progress.running) {
                batch.forEach { rows[it] = Waiting }
                progress.current?.let { rows[it] = Exporting(fraction) }
            }
            for ((key, outcome) in progress.outcomes) {
                val row = when (outcome) {
                    CompressionOutcome.Pending -> CopySaved
                    CompressionOutcome.Completed -> Completed
                    CompressionOutcome.Kept -> KeptOriginal(KeepReason.BothVersions)
                    CompressionOutcome.Failed -> Failed
                    CompressionOutcome.Skipped -> if (key in skipped) skipped[key] else KeptOriginal(KeepReason.NoSavings)
                }
                if (row == null) rows.remove(key) else rows[key] = row
            }
            return rows
        }
    }
}

/** A message of a compression tool, shown in [CompressionMessageDialog]. */
sealed interface CompressionMessage {
    data object NotEnoughSpace : CompressionMessage

    data object Busy : CompressionMessage

    data object NotVisible : CompressionMessage

    data object DatabaseUnavailable : CompressionMessage

    /** COMP-11: one summary after a batch with failures. */
    data class Summary(val done: Int, val failed: Int) : CompressionMessage

    /** A photo's size check failed. The log has the cause; the dialog has a fixed, translated text. */
    data object MeasureFailed : CompressionMessage

    companion object {
        fun of(start: CompressionRunner.Start): CompressionMessage? = when (start) {
            CompressionRunner.Start.Started -> null
            CompressionRunner.Start.NotEnoughSpace -> NotEnoughSpace
            CompressionRunner.Start.Busy -> Busy
            CompressionRunner.Start.NotVisible -> NotVisible
            CompressionRunner.Start.DatabaseUnavailable -> DatabaseUnavailable
        }
    }
}

/**
 * The batch side of a compression tool (PRD §3.3), for its ViewModel: reconcile on open, start and stop, the rows,
 * the kept originals with Try Again, Remove Copies and Keep Both, and the messages. Both tools share one [runner];
 * the progress and the kept originals of the other [type] do not show here. Runs in [scope], the ViewModel's.
 */
class CompressionSession(private val runner: CompressionRunner, private val type: CompressionMediaType, private val scope: CoroutineScope) {
    /** This tool's batch or retry; null when idle or when it belongs to the other tool. */
    val progress: StateFlow<CompressionProgress?> = runner.progress
        .map { p -> p.takeIf { it.mediaType == type && it.phase != Phase.Idle } }
        .stateIn(scope, SharingStarted.Eagerly, null)

    private val keptRows = MutableStateFlow<List<CompressionRecord>>(emptyList())

    /** The kept-originals list (`CompressionRunner.keptOriginals`) of this media type. */
    val kept: StateFlow<List<CompressionRecord>> = keptRows.asStateFlow()

    private val shown = MutableStateFlow<CompressionMessage?>(null)
    val message: StateFlow<CompressionMessage?> = shown.asStateFlow()

    private val batch = MutableStateFlow(emptySet<String>())
    private val before = MutableStateFlow(emptyMap<String, CompressionRow>())
    private val skipped = MutableStateFlow(emptyMap<String, CompressionRow?>())

    init {
        scope.launch {
            runner.reconcile()
            refreshKept()
        }
        scope.launch {
            // The end of a batch or retry seen on this screen; a batch that ended before it opened shows no summary.
            runner.progress.map { it.phase }.distinctUntilChanged().drop(1).filter { it == Phase.Done }.collect {
                val done = runner.progress.value
                if (done.mediaType != type) return@collect
                refreshKept()
                val failed = done.count(CompressionOutcome.Failed)
                if (failed > 0) {
                    val saved = done.count(CompressionOutcome.Completed) + done.count(CompressionOutcome.Kept) + done.count(CompressionOutcome.Pending)
                    shown.value = CompressionMessage.Summary(saved, failed)
                }
            }
        }
    }

    /** The rows by original key. [fraction]: the share of the current item that is done, when the encoder knows it. */
    fun rows(fraction: Flow<Float?> = flowOf(null)): Flow<Map<String, CompressionRow>> =
        combine(combine(progress, batch, before, ::Triple), skipped, fraction) { (progress, batch, before), skipped, fraction ->
            CompressionRow.of(progress, batch, before, skipped, fraction)
        }

    /** Starts [items] with [encoder]. [settled]: rows the tool kept back itself, for example an unknown size (COMP-07). */
    fun start(items: List<MediaItem>, encoder: Encoder, replaceOriginals: Boolean, settled: Map<String, CompressionRow> = emptyMap()) {
        if (items.isEmpty()) {
            before.value = settled
            return
        }
        val start = runner.start(items, encoder, replaceOriginals)
        // A refused start leaves the rows of the batch that runs, if any, as they are.
        if (start == CompressionRunner.Start.Started) {
            before.value = settled
            skipped.value = emptyMap()
            batch.value = items.mapTo(HashSet()) { it.key }
        }
        shown.value = CompressionMessage.of(start)
    }

    /** The row of [key] when its outcome is `Skipped`, for example a size limit it cannot reach. */
    fun skip(key: String, row: CompressionRow) = skipped.update { it + (key to row) }

    /** Cancel: the current item ends with no row (COMP-08). */
    fun stop() {
        runner.progress.value.current?.let { key -> skipped.update { it + (key to null) } }
        runner.stop()
    }

    fun tryAgain() = retry { runner.trashOriginals(it) }

    /** The originals stay and the copies go: those rows go back to no state (iOS `removeCopies`). */
    fun removeCopies() = retry { rows ->
        skipped.update { it + rows.associate { row -> row.originalKey to null } }
        runner.removeCopies(rows)
    }

    fun keepBoth() {
        runner.keepBoth(keptRows.value)
        keptRows.value = emptyList()
    }

    fun dismissMessage() {
        shown.value = null
    }

    fun show(message: CompressionMessage) {
        shown.value = message
    }

    private fun retry(action: (List<CompressionRecord>) -> CompressionRunner.Start) {
        val rows = keptRows.value
        if (rows.isEmpty()) return
        before.value = emptyMap()
        batch.value = emptySet()
        val start = action(rows)
        if (start == CompressionRunner.Start.Started) keptRows.value = emptyList()
        shown.value = CompressionMessage.of(start)
    }

    private suspend fun refreshKept() {
        keptRows.value = runner.keptOriginals().filter { it.mediaType == type }
    }
}

/**
 * The MIME types the device can encode, lower case, for the D5 and D6 codec choices. With a [width] and [height], only the
 * video types whose encoder takes that size: an encoder with a lower limit scales the frame down (SPIKES, Pass 3 item 4).
 */
fun deviceEncoderTypes(width: Int = 0, height: Int = 0): Set<String> =
    MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.filter { it.isEncoder }.flatMapTo(HashSet()) { info ->
        info.supportedTypes.filter { type ->
            width <= 0 || info.getCapabilitiesForType(type).videoCapabilities?.isSizeSupported(width, height) != false
        }.map { it.lowercase() }
    }

/** The state line under a compression row. */
@Composable
fun CompressionRowLabel(row: CompressionRow?, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val style = MaterialTheme.typography.bodySmall
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    when (row) {
        null, CompressionRow.Waiting -> Unit
        is CompressionRow.Exporting -> {
            val fraction = row.fraction
            if (fraction == null) {
                LinearProgressIndicator(modifier.width(80.dp))
            } else {
                LinearProgressIndicator(progress = { fraction.coerceIn(0f, 1f) }, modifier = modifier.width(80.dp))
            }
        }
        CompressionRow.CopySaved -> Text(stringResource(R.string.copy_saved), modifier, style = style, color = muted)
        CompressionRow.Completed -> Text(stringResource(R.string.done), modifier, style = style, color = muted)
        is CompressionRow.KeptOriginal -> Text(
            if (row.reason == KeepReason.AlreadyUnder) {
                stringResource(row.reason.text, Formatters.fileSize(context, row.limitBytes))
            } else {
                stringResource(row.reason.text)
            },
            modifier,
            style = style,
            color = muted,
        )
        CompressionRow.Failed -> Text(stringResource(R.string.failed), modifier, style = style, color = MaterialTheme.colorScheme.error)
    }
}

/** "Delete Originals" (PRD §3.3): off saves the copies and keeps the originals. */
@Composable
fun DeleteOriginalsSwitch(checked: Boolean, onChange: (Boolean) -> Unit, modifier: Modifier = Modifier) {
    val enabled = LocalMediaChangesEnabled.current
    Row(
        modifier
            .heightIn(min = 48.dp)
            .toggleable(value = checked, enabled = enabled, role = Role.Switch, onValueChange = onChange),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
    ) {
        Text(stringResource(R.string.delete_originals), style = MaterialTheme.typography.bodyMedium)
        Switch(checked = checked, enabled = enabled, onCheckedChange = null)
    }
}

/**
 * The bottom bar of a compression tool: while [progress] runs, its step and Cancel (step 1 only: step 2 is one
 * system dialog). Else, with marks: the count, the size, [quality] (the preset menu for the marks) and Compress.
 */
@Composable
fun CompressionBar(
    selected: List<MediaItem>,
    progress: CompressionProgress?,
    onCompress: () -> Unit,
    onCancel: () -> Unit,
    @StringRes action: Int = R.string.compress,
    quality: @Composable () -> Unit,
) {
    if (progress?.running != true && selected.isEmpty()) return
    Surface(color = panelColor) {
        val inset = Modifier
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom))
            .fillMaxWidth()
        if (progress?.running == true) {
            Row(inset.padding(end = Spacing.sm), verticalAlignment = Alignment.CenterVertically) {
                ReplaceOriginalsNotice(progress, Modifier.weight(1f))
                if (progress.phase == Phase.Copying) {
                    TextButton(onClick = onCancel) {
                        Text(stringResource(R.string.cancel), color = MaterialTheme.colorScheme.error)
                    }
                }
            }
        } else {
            FlowRow(
                inset.padding(horizontal = Spacing.lg, vertical = Spacing.sm),
                horizontalArrangement = Arrangement.spacedBy(Spacing.md),
                verticalArrangement = Arrangement.spacedBy(Spacing.xs),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(pluralStringResource(R.plurals.n_selected, selected.size, selected.size), style = MaterialTheme.typography.labelLarge)
                    Text(sizeText(selected), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    quality()
                }
                Button(onClick = onCompress, enabled = LocalMediaChangesEnabled.current, modifier = Modifier.heightIn(min = 52.dp)) { Text(stringResource(action)) }
            }
        }
    }
}

/** Compression History (iOS: the clock button of the Shrink tools). */
@Composable
fun CompressionHistoryButton(onOpenHistory: () -> Unit) = IconButton(onClick = onOpenHistory) {
    Icon(painterResource(R.drawable.ic_history), contentDescription = stringResource(R.string.compression_history))
}

/**
 * [label] opens [groups] of choices (iOS preset `Menu`); a group's title, when it has one, heads it. [current] has the
 * check. Plain text, not a button: a wrapped label at large font stays whole and lines up with the row's text.
 */
@Composable
fun <T> PresetMenu(
    label: String,
    groups: List<Pair<String?, List<T>>>,
    current: T?,
    name: @Composable (T) -> String,
    onPick: (T) -> Unit,
    modifier: Modifier = Modifier,
    description: @Composable (T) -> String? = { null },
) {
    var open by remember { mutableStateOf(false) }
    Box(modifier) {
        Text(
            label,
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier
                .clickable(role = Role.Button) { open = true }
                .heightIn(min = 48.dp)
                .wrapContentHeight(),
        )
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            groups.forEach { (title, choices) ->
                if (title != null) {
                    Text(
                        title,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = Spacing.md, vertical = Spacing.sm),
                    )
                }
                choices.forEach { choice ->
                    DropdownMenuItem(
                        text = {
                            Column {
                                Text(name(choice))
                                description(choice)?.let {
                                    Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        },
                        onClick = {
                            open = false
                            onPick(choice)
                        },
                        trailingIcon = if (choice == current) {
                            { Icon(painterResource(R.drawable.ic_check), contentDescription = null) }
                        } else {
                            null
                        },
                    )
                }
            }
        }
    }
}

/** Keeps the display on while it is in the composition (iOS `isIdleTimerDisabled` during a batch). */
@Composable
fun KeepScreenOn() {
    val view = LocalView.current
    DisposableEffect(view) {
        view.keepScreenOn = true
        onDispose { view.keepScreenOn = false }
    }
}

/** [message] as a dialog. [notEnoughSpace]: the tool's free-space text (photos or videos). */
@Composable
fun CompressionMessageDialog(message: CompressionMessage, @StringRes notEnoughSpace: Int, onDismiss: () -> Unit) {
    val (title, body) = when (message) {
        CompressionMessage.NotEnoughSpace -> stringResource(R.string.not_enough_space) to stringResource(notEnoughSpace)
        CompressionMessage.Busy -> null to stringResource(R.string.cleanup_compression_busy)
        CompressionMessage.NotVisible -> null to stringResource(R.string.cleanup_compression_not_visible)
        CompressionMessage.DatabaseUnavailable -> stringResource(R.string.something_went_wrong) to
            stringResource(R.string.platform_the_on_device_database_for_your_cleanup_history_couldn_t_be)
        is CompressionMessage.Summary ->
            null to stringResource(R.string.compressed_n_of_n_n_failed, message.done, message.done + message.failed, message.failed)
        CompressionMessage.MeasureFailed -> stringResource(R.string.something_went_wrong) to stringResource(R.string.failed_to_re_encode_the_photo)
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = title?.let { { Text(it) } },
        text = { Text(body) },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.ok)) } },
    )
}

@ThemePreviews
@Preview(name = "Font 2x", fontScale = 2f)
@Composable
private fun CompressionBarPreview() = TidyTheme {
    val items = listOf(sampleItem(1, 6_400_000), sampleItem(2, 4_100_000))
    Column(verticalArrangement = Arrangement.spacedBy(Spacing.md)) {
        CompressionBar(items, null, {}, {}) { TextButton(onClick = {}) { Text("Quality: Balanced") } }
        CompressionBar(items, previewProgress(Phase.Copying), {}, {}) {}
        DeleteOriginalsSwitch(checked = true, onChange = {})
        listOf(
            CompressionRow.Exporting(0.4f), CompressionRow.CopySaved, CompressionRow.KeptOriginal(KeepReason.CannotFit),
            CompressionRow.KeptOriginal(KeepReason.AlreadyUnder, 2_000_000), CompressionRow.Failed,
        ).forEach { CompressionRowLabel(it, Modifier.padding(horizontal = Spacing.lg)) }
    }
}
