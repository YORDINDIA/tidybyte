package com.sakshammittal.tidybyte.feature.access

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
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

/** AND-06: the optional "Media management" explainer (SP2) and both of its actions. */
@RunWith(AndroidJUnit4::class)
class ManageMediaSheetTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Test
    fun explainsAndBothActionsWork() {
        val taps = mutableListOf<String>()
        composeRule.setContent { TidyTheme { ManageMediaSheet(onAllow = { taps += "allow" }, onDismiss = { taps += "dismiss" }) } }
        composeRule.onNodeWithText(context.getString(R.string.access_manage_media_title)).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.access_manage_media_body)).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.access_manage_media_allow)).performClick()
        composeRule.onNodeWithText(context.getString(R.string.not_now)).performClick()
        composeRule.runOnIdle { assertEquals(listOf("allow", "dismiss"), taps.distinct()) }
    }
}
