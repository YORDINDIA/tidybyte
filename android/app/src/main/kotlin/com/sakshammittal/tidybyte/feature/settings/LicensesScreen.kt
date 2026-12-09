package com.sakshammittal.tidybyte.feature.settings

import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.sakshammittal.tidybyte.R
import com.sakshammittal.tidybyte.core.designsystem.component.ToolScaffold
import com.sakshammittal.tidybyte.core.designsystem.component.ToolState

/** Settings > About > Open-source licenses (PRD §6.1). The text is the static asset `res/raw/third_party_licenses.txt`. */
@Composable
fun LicensesScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val text = remember { context.resources.openRawResource(R.raw.third_party_licenses).bufferedReader().use { it.readText() } }
    LicensesContent(text, onBack)
}

@Composable
internal fun LicensesContent(text: String, onBack: () -> Unit) {
    ToolScaffold(
        title = stringResource(R.string.settings_open_source_licenses),
        state = ToolState.Results,
        onBack = onBack,
        results = {
            Text(
                text,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.verticalScroll(rememberScrollState()).padding(16.dp),
            )
        },
    )
}
