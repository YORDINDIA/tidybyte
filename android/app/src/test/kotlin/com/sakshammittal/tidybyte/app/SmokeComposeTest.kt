package com.sakshammittal.tidybyte.app

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SmokeComposeTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun showsTheShell() {
        composeRule.setContent { androidx.compose.runtime.CompositionLocalProvider(com.sakshammittal.tidybyte.app.LocalAppContainer provides androidx.test.core.app.ApplicationProvider.getApplicationContext<com.sakshammittal.tidybyte.app.TidyApplication>().container) { TidyApp() } }
        composeRule.onNodeWithText("Storage").assertIsDisplayed()
    }
}
