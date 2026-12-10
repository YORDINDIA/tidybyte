package com.sakshammittal.tidybyte.feature.googlephotos

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.sakshammittal.tidybyte.R
import com.sakshammittal.tidybyte.core.designsystem.theme.Spacing

/** The library the Cleanup and Storage tools work on. The raw name is stored in `Preferences.mediaSource`. */
enum class MediaSource { Device, GooglePhotos }

fun mediaSourceOf(raw: String?): MediaSource = MediaSource.entries.firstOrNull { it.name == raw } ?: MediaSource.Device

/**
 * The "This phone" / "Google Photos" switch. It shows only when [backend] exists: the standard build and a build
 * without a client ID have none, so they show the phone content and no switch (PRD §8 Media source).
 */
@Composable
fun MediaSourceGate(
    backend: GooglePhotosBackend?,
    source: MediaSource,
    onSourceChange: (MediaSource) -> Unit,
    device: @Composable () -> Unit,
    googlePhotos: @Composable () -> Unit,
) {
    val effective = if (backend == null) MediaSource.Device else source
    Column(Modifier.fillMaxSize()) {
        if (backend != null) {
            SingleChoiceSegmentedButtonRow(
                Modifier.fillMaxWidth().padding(horizontal = Spacing.lg, vertical = Spacing.sm),
            ) {
                MediaSource.entries.forEachIndexed { index, option ->
                    SegmentedButton(
                        selected = effective == option,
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
        }
        Box(Modifier.weight(1f)) {
            if (effective == MediaSource.GooglePhotos && backend != null) googlePhotos() else device()
        }
    }
}
