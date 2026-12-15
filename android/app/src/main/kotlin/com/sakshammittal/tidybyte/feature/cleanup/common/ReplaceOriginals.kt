package com.sakshammittal.tidybyte.feature.cleanup.common

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.sakshammittal.tidybyte.R
import com.sakshammittal.tidybyte.core.designsystem.component.LocalMediaChangesEnabled
import com.sakshammittal.tidybyte.core.data.db.CompressionOutcome
import com.sakshammittal.tidybyte.core.designsystem.theme.TidyTheme
import com.sakshammittal.tidybyte.core.work.compression.CompressionProgress
import com.sakshammittal.tidybyte.core.work.compression.CompressionWorker

/*
 * The copy of the replace flows (iOS `ReplaceOriginalsNotice.swift`): copies are saved first, then one trash
 * consent covers every original. Users who see that dialog with no context think their media is being lost, so
 * the order is stated before the start, during the work, and after a decline.
 */

/**
 * The confirm message before a replace batch starts. [copies]: what step 1 makes, for example
 * `stringResource(R.string.a_new_smaller_copy_of_each_photo)`; [originals]: what step 2 trashes.
 */
@Composable
fun replaceOriginalsExplainer(copies: String, originals: String): String =
    stringResource(R.string.platform_s_1_tidybyte_saves_x_2_when_all_copies_are_saved_ios_asks_yo, copies, originals)

/** The running step and its progress, for the bottom bar of a compression tool while [progress] runs. */
@Composable
fun ReplaceOriginalsNotice(progress: CompressionProgress, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(CompressionWorker.stepText(LocalContext.current, progress), style = MaterialTheme.typography.bodyMedium)
        if (progress.phase == CompressionProgress.Phase.Confirming || progress.total == 0) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
        } else {
            LinearProgressIndicator(progress = { progress.done.toFloat() / progress.total }, modifier = Modifier.fillMaxWidth())
        }
    }
}

/**
 * The kept-originals list after a decline or a failed trash: "N originals kept". [onTryAgain] asks for the trash
 * consent again (`CompressionRunner.trashOriginals` with `keptOriginals()`), [onRemoveCopies] trashes the copies
 * instead, and [onKeepBoth] closes it with both versions in the library.
 */
@Composable
fun OriginalsKeptDialog(count: Int, onTryAgain: () -> Unit, onRemoveCopies: () -> Unit, onKeepBoth: () -> Unit) {
    AlertDialog(
        onDismissRequest = onKeepBoth,
        title = { Text(pluralStringResource(R.plurals.cleanup_n_originals_kept, count, count)) },
        text = { Text(stringResource(R.string.your_new_copies_are_saved_nothing_was_lost_try_again_to_de_2)) },
        confirmButton = { TextButton(onClick = onTryAgain, enabled = LocalMediaChangesEnabled.current) { Text(stringResource(R.string.try_again)) } },
        dismissButton = {
            TextButton(onClick = onRemoveCopies, enabled = LocalMediaChangesEnabled.current) { Text(stringResource(R.string.remove_copies)) }
            TextButton(onClick = onKeepBoth) { Text(stringResource(R.string.keep_both)) }
        },
    )
}

internal fun previewProgress(phase: CompressionProgress.Phase) = CompressionProgress(
    phase = phase,
    total = 5,
    replaceOriginals = true,
    outcomes = mapOf("a" to CompressionOutcome.Pending, "b" to CompressionOutcome.Pending),
)

@ThemePreviews
@Preview(name = "Font 2x", fontScale = 2f)
@Composable
private fun ReplaceOriginalsNoticePreview() = TidyTheme {
    Column {
        ReplaceOriginalsNotice(previewProgress(CompressionProgress.Phase.Copying))
        ReplaceOriginalsNotice(previewProgress(CompressionProgress.Phase.Confirming))
    }
}

@ThemePreviews
@Preview(name = "Font 2x", fontScale = 2f)
@Composable
private fun OriginalsKeptDialogPreview() = TidyTheme { OriginalsKeptDialog(3, {}, {}, {}) }
