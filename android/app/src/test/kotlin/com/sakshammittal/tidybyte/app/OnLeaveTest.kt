package com.sakshammittal.tidybyte.app

import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The limited-library notice is marked read when the Swipe home banner leaves the screen, not on a rotation. */
@RunWith(AndroidJUnit4::class)
class OnLeaveTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun leavingTheCompositionIsALeave() {
        var leaves = 0
        var shown by mutableStateOf(true)
        composeRule.setContent { if (shown) OnLeave { leaves++ } }
        composeRule.runOnIdle { shown = false }
        composeRule.runOnIdle { assertEquals(1, leaves) }
    }

    @Test
    fun aRotationIsNotALeave() {
        var leaves = 0
        composeRule.setContent { OnLeave { leaves++ } }
        composeRule.waitForIdle()
        composeRule.activityRule.scenario.recreate()
        assertEquals(0, leaves)
    }
}
