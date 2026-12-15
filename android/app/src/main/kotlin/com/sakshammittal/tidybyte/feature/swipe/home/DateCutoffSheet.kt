package com.sakshammittal.tidybyte.feature.swipe.home

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SelectableDates
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import com.sakshammittal.tidybyte.R
import com.sakshammittal.tidybyte.core.designsystem.component.SectionTitle
import com.sakshammittal.tidybyte.core.designsystem.component.panelColor
import com.sakshammittal.tidybyte.core.designsystem.theme.Spacing
import java.time.LocalDate
import java.time.ZoneOffset

/** DatePicker millis are UTC midnights. */
internal fun LocalDate.utcMillis() = atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()

internal fun utcDate(millis: Long): LocalDate = LocalDate.ofEpochDay(Math.floorDiv(millis, 86_400_000L))

/**
 * "Photos Before a Date" (iOS `SwipeDateCutoffSheet`): presets 6 Months, 1 Year and 3 Years, one year ago by
 * default, no future day. [onStart] gets the chosen day; `SwipeFilter.AllMediaBefore` runs to its end.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun DateCutoffSheet(today: LocalDate, onDismiss: () -> Unit, onStart: (LocalDate) -> Unit) {
    val presets = listOf(R.string.s_6_months to 6L, R.string.s_1_year to 12L, R.string.s_3_years to 36L)
    val latest = today.utcMillis()
    val state = rememberDatePickerState(
        initialSelectedDateMillis = today.minusYears(1).utcMillis(),
        yearRange = 1900..today.year,
        selectableDates = remember(latest) {
            object : SelectableDates {
                override fun isSelectableDate(utcTimeMillis: Long) = utcTimeMillis <= latest
            }
        },
    )
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberBottomSheetState(
            initialValue = SheetValue.Hidden,
            enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded),
        ),
        containerColor = panelColor,
    ) {
        // Scrolls, so the note under the calendar is never clipped on a small phone or at large text sizes.
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = Spacing.lg), verticalArrangement = Arrangement.spacedBy(Spacing.md)) {
            SectionTitle(stringResource(R.string.photos_before_a_date))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                presets.forEach { (label, months) ->
                    val day = today.minusMonths(months)
                    FilterChip(
                        selected = state.selectedDateMillis == day.utcMillis(),
                        onClick = {
                            state.selectedDateMillis = day.utcMillis()
                            state.displayedMonthMillis = day.withDayOfMonth(1).utcMillis()
                        },
                        label = { Text(stringResource(label)) },
                    )
                }
            }
            // The sheet's own surface: the default container reads as a grey box inside the sheet.
            DatePicker(state, title = null, showModeToggle = false, colors = DatePickerDefaults.colors(containerColor = Color.Transparent))
            Text(
                stringResource(R.string.the_session_includes_every_photo_and_video_taken_on_or_befor),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth(),
            )
            Row(Modifier.fillMaxWidth().padding(bottom = Spacing.lg), horizontalArrangement = Arrangement.spacedBy(Spacing.sm, androidx.compose.ui.Alignment.End)) {
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
                Button(onClick = { state.selectedDateMillis?.let { onStart(utcDate(it)) } }, enabled = state.selectedDateMillis != null) {
                    Text(stringResource(R.string.start))
                }
            }
        }
    }
}
