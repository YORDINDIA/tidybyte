package com.sakshammittal.tidybyte.feature.googlephotos

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.sakshammittal.tidybyte.R
import com.sakshammittal.tidybyte.core.designsystem.component.canvasColor
import com.sakshammittal.tidybyte.core.designsystem.theme.Spacing

/** The library the Cleanup and Storage tools work on. The raw name is stored in `Preferences.mediaSource`. */
enum class MediaSource { Device, GooglePhotos }

fun mediaSourceOf(raw: String?): MediaSource = MediaSource.entries.firstOrNull { it.name == raw } ?: MediaSource.Device

/** The "This phone" / "Google Photos" switch above the content of [source] (PRD §8 Media source). */
@Composable
fun MediaSourceGate(
    source: MediaSource,
    onSourceChange: (MediaSource) -> Unit,
    device: @Composable () -> Unit,
    googlePhotos: @Composable () -> Unit,
) {
    Column(
        Modifier.fillMaxSize().background(canvasColor).windowInsetsPadding(
            WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal),
        ),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        SingleChoiceSegmentedButtonRow(
            Modifier.widthIn(max = 640.dp).fillMaxWidth().padding(horizontal = Spacing.lg, vertical = Spacing.sm),
        ) {
            MediaSource.entries.forEachIndexed { index, option ->
                SegmentedButton(
                    selected = source == option,
                    onClick = { onSourceChange(option) },
                    shape = SegmentedButtonDefaults.itemShape(index, MediaSource.entries.size),
                ) {
                    Text(
                        stringResource(
                            if (option == MediaSource.Device) R.string.googlephotos_source_this_phone else R.string.google_photos,
                        ),
                    )
                }
            }
        }
        Box(Modifier.weight(1f)) {
            if (source == MediaSource.GooglePhotos) googlePhotos() else device()
        }
    }
}
