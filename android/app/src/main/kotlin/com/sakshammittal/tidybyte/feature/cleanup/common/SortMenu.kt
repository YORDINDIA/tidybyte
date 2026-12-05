package com.sakshammittal.tidybyte.feature.cleanup.common

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import com.sakshammittal.tidybyte.R

/**
 * One checked choice from [options] (iOS `SortMenu`): the sorts ([ItemSort], [GroupSort]) with the default [title], and
 * the media filter ([MediaFilter]) with `title = R.string.filter`. The caller places it, usually in the top bar.
 */
@Composable
fun <T> SortMenu(
    selected: T,
    options: List<T>,
    @StringRes label: (T) -> Int,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
    @StringRes title: Int = R.string.sort,
) {
    var open by remember { mutableStateOf(false) }
    Box(modifier) {
        TextButton(onClick = { open = true }) { Text(stringResource(title)) }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            options.forEach { option ->
                val checked = option == selected
                DropdownMenuItem(
                    text = { Text(stringResource(label(option))) },
                    onClick = {
                        open = false
                        onSelect(option)
                    },
                    trailingIcon = if (checked) {
                        { Icon(painterResource(R.drawable.ic_check), contentDescription = null) }
                    } else {
                        null
                    },
                    modifier = Modifier.semantics {
                        role = Role.RadioButton
                        this.selected = checked
                    },
                )
            }
        }
    }
}
