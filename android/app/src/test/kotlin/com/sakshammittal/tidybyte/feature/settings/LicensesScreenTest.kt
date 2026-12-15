package com.sakshammittal.tidybyte.feature.settings

import android.content.Context
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sakshammittal.tidybyte.R
import com.sakshammittal.tidybyte.core.designsystem.theme.TidyTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** AND-42 licenses (PRD §6.1): the Open-source licenses row opens this screen, which shows the bundled asset in full. */
@RunWith(AndroidJUnit4::class)
class LicensesScreenTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Test
    fun showsTheBundledTextWithEachProjectAndTheApacheTerms() {
        composeRule.setContent { TidyTheme { LicensesScreen(onBack = {}) } }
        composeRule.onNodeWithText("Apache License", substring = true).assertTextContains("LiteRT", substring = true)
        composeRule.onNodeWithText("Apache License", substring = true).assertTextContains("MobileNet-V3-small", substring = true)
        composeRule.onNodeWithText("Apache License", substring = true).assertTextContains("ML Kit Terms of Service", substring = true)
        composeRule.onNodeWithText("Apache License", substring = true).assertTextContains("limitations under the License.", substring = true)
    }

    @Test
    fun backReturnsToSettings() {
        var backs = 0
        composeRule.setContent { TidyTheme { LicensesScreen(onBack = { backs++ }) } }
        composeRule.onNodeWithContentDescription(context.getString(R.string.designsystem_back)).performClick()
        assertEquals(1, backs)
    }
}
