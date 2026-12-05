package com.sakshammittal.tidybyte.feature.cleanup.common

import android.content.res.Configuration
import androidx.compose.ui.tooling.preview.Preview

/** Light, dark and Arabic (RTL), for the previews of this package. */
@Preview(name = "Light")
@Preview(name = "Dark", uiMode = Configuration.UI_MODE_NIGHT_YES or Configuration.UI_MODE_TYPE_NORMAL)
@Preview(name = "Arabic", locale = "ar")
internal annotation class ThemePreviews
