package com.sakshammittal.tidybyte.app.navigation

import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sakshammittal.tidybyte.R
import com.sakshammittal.tidybyte.app.RootScaffold
import com.sakshammittal.tidybyte.core.designsystem.theme.TidyTheme
import com.sakshammittal.tidybyte.core.media.api.CleanupTool
import com.sakshammittal.tidybyte.feature.storage.DASHBOARD_LIST_TAG
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
class NavShellTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private lateinit var navigator: Navigator

    private fun text(id: Int) = composeRule.activity.getString(id)

    private fun setShell() {
        composeRule.setContent {
            androidx.compose.runtime.CompositionLocalProvider(com.sakshammittal.tidybyte.app.LocalAppContainer provides androidx.test.core.app.ApplicationProvider.getApplicationContext<com.sakshammittal.tidybyte.app.TidyApplication>().container) { TidyTheme { RootScaffold(rememberNavigator(SessionGate()).also { navigator = it }) } }
        }
    }

    // A tab item is the only node with this label that also reports a selected state.
    private fun tab(label: Int) =
        composeRule.onNode(hasText(text(label)) and SemanticsMatcher.keyIsDefined(SemanticsProperties.Selected))

    private fun systemBack() {
        composeRule.runOnUiThread { composeRule.activity.onBackPressedDispatcher.onBackPressed() }
        composeRule.waitForIdle()
    }

    @Test
    fun showsFourTabsWithSwipeSelected() {
        setShell()
        listOf(R.string.swipe, R.string.cleanup, R.string.storage, R.string.settings).forEach { tab(it).assertIsDisplayed() }
        tab(R.string.swipe).assertIsSelected()
    }

    @Test
    @Config(qualifiers = "w915dp-h412dp-land-xhdpi")
    fun landscapeLeavesRoomForThePhotoAndKeepsAllFourTabsReachable() {
        setShell()
        val bounds = listOf(R.string.swipe, R.string.cleanup, R.string.storage, R.string.settings).map {
            tab(it).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        }
        bounds.zipWithNext().forEach { (first, next) ->
            assertTrue("tabs stack vertically beside the photo", first.bottom <= next.top)
        }
        tab(R.string.settings).performClick().assertIsSelected()
    }

    @Test
    fun switchingTabsKeepsEachStack() {
        setShell()
        tab(R.string.cleanup).performClick()
        composeRule.onNodeWithText(text(R.string.duplicates)).performClick()
        composeRule.onAllNodesWithText(text(R.string.duplicates)).onFirst().assertIsDisplayed()

        tab(R.string.storage).performClick()
        storageSavingsRow() // Waits until the row is scrolled into view and displayed.

        tab(R.string.cleanup).performClick()
        composeRule.onNodeWithContentDescription(text(R.string.designsystem_back)).assertIsDisplayed()
        composeRule.runOnIdle {
            assertEquals(listOf(Route.Cleanup, Route.Tool(CleanupTool.Duplicates)), navigator.state.stacks.getValue(Tab.Cleanup).toList())
        }
    }

    @Test
    fun backPopsWithinTheTab() {
        setShell()
        tab(R.string.storage).performClick()
        clickStorageSavingsRow()
        composeRule.runOnIdle { assertEquals(Route.Activity, navigator.state.currentStack.last()) }

        systemBack()

        composeRule.runOnIdle {
            assertEquals(Tab.Storage, navigator.state.selected)
            assertEquals(listOf<Route>(Route.Storage), navigator.state.currentStack.toList())
        }
        storageSavingsRow() // Waits until the row is scrolled into view and displayed.
    }

    @Test
    fun backAtAnotherTabRootReturnsToSwipeAndKeepsThatStack() {
        setShell()
        tab(R.string.cleanup).performClick()
        composeRule.onNodeWithText(text(R.string.large_files)).performClick()
        systemBack()
        systemBack()

        composeRule.runOnIdle { assertEquals(Tab.Swipe, navigator.state.selected) }
        tab(R.string.swipe).assertIsSelected()
        composeRule.runOnIdle {
            assertEquals(listOf<Route>(Route.Cleanup), navigator.state.stacks.getValue(Tab.Cleanup).toList())
        }
    }

    @Test
    fun settingsRowsOpenTheirScreens() {
        setShell()
        tab(R.string.settings).performClick()
        composeRule.onNodeWithText(text(R.string.platform_recently_deleted)).performClick()
        composeRule.runOnIdle { assertEquals(Route.RecentlyDeleted, navigator.state.currentStack.last()) }
        systemBack()
        composeRule.onNodeWithText(text(R.string.swipe_guide)).performClick()
        composeRule.runOnIdle { assertEquals(Route.Onboarding, navigator.state.currentStack.last()) }
    }

    @Test
    fun compressionToolOpensHistory() {
        setShell()
        composeRule.runOnIdle { navigator.handle(DeepLink.Tool(CleanupTool.VideoCompression)) }
        composeRule.onNodeWithContentDescription(text(R.string.compression_history)).performClick()
        composeRule.runOnIdle { assertEquals(Route.CompressionHistory, navigator.state.currentStack.last()) }
    }

    /** The Storage dashboard's "Your savings" row, scrolled into view: the list is lazy and loads after the tab opens. */
    /** The dashboard sections load one by one and can move the row between a find and a tap: retry both together. */
    private fun clickStorageSavingsRow() {
        composeRule.waitUntil(10_000) {
            composeRule.onAllNodes(hasTestTag(DASHBOARD_LIST_TAG)).fetchSemanticsNodes().isNotEmpty() &&
                runCatching {
                    composeRule.onNodeWithTag(DASHBOARD_LIST_TAG).performScrollToNode(hasText(text(R.string.storage_your_savings)))
                    composeRule.onNodeWithText(text(R.string.storage_your_savings)).performClick()
                }.isSuccess
        }
    }

    private fun storageSavingsRow(): SemanticsNodeInteraction {
        composeRule.waitUntil(10_000) {
            composeRule.onAllNodes(hasTestTag(DASHBOARD_LIST_TAG)).fetchSemanticsNodes().isNotEmpty() &&
                runCatching {
                    composeRule.onNodeWithTag(DASHBOARD_LIST_TAG).performScrollToNode(hasText(text(R.string.storage_your_savings)))
                    composeRule.onNodeWithText(text(R.string.storage_your_savings)).assertIsDisplayed()
                }.isSuccess
        }
        return composeRule.onNodeWithText(text(R.string.storage_your_savings))
    }
}
