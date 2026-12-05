package com.sakshammittal.tidybyte.feature.onboarding

import android.content.res.Configuration
import androidx.compose.runtime.Composable
import androidx.compose.ui.tooling.preview.Preview
import com.sakshammittal.tidybyte.core.designsystem.theme.TidyTheme

// Studio previews in light, dark and Arabic. The first page's gesture demo comes from the app; see SwipePreviews.

@Preview(name = "Light", showBackground = true)
@Preview(name = "Dark", uiMode = Configuration.UI_MODE_NIGHT_YES, showBackground = true)
@Preview(name = "Arabic", locale = "ar", showBackground = true)
internal annotation class OnboardingPreviews

@OnboardingPreviews
@Composable
private fun OnboardingPrivacyPreview() {
    TidyTheme { OnboardingContent(asks = true, waiting = false, onFinish = {}, onAllow = {}, gesturePreview = {}, initialPage = 1) }
}

@OnboardingPreviews
@Composable
private fun OnboardingAccessPreview() {
    TidyTheme { OnboardingContent(asks = true, waiting = false, onFinish = {}, onAllow = {}, gesturePreview = {}, initialPage = 2) }
}
