package com.sakshammittal.tidybyte.core.designsystem.component

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import com.sakshammittal.tidybyte.R
import com.sakshammittal.tidybyte.core.designsystem.theme.LocalTidyColors

/** Confirms moving [count] items to the trash, where they stay restorable for 30 days. */
@Composable
fun DestructiveConfirmDialog(count: Int, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(painterResource(R.drawable.ic_delete), contentDescription = null) },
        title = { Text(pluralStringResource(R.plurals.platform_delete_n_items_from_photos, count, count)) },
        text = { Text(stringResource(R.string.platform_deleted_items_go_to_recently_deleted_in_photos_where_you_can)) },
        confirmButton = {
            TextButton(
                onClick = onConfirm,
                enabled = LocalMediaChangesEnabled.current,
                colors = ButtonDefaults.textButtonColors(contentColor = LocalTidyColors.current.deleteText),
            ) { Text(pluralStringResource(R.plurals.delete_n_item, count, count)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}
