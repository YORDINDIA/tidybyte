package com.sakshammittal.tidybyte.app.navigation

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.setContent
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollToNode
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.sakshammittal.tidybyte.R
import com.sakshammittal.tidybyte.app.MainActivity
import com.sakshammittal.tidybyte.app.RootScaffold
import com.sakshammittal.tidybyte.app.TidyApplication
import com.sakshammittal.tidybyte.core.data.prefs.PrefKeys
import com.sakshammittal.tidybyte.core.designsystem.theme.TidyTheme
import com.sakshammittal.tidybyte.core.designsystem.titleRes
import com.sakshammittal.tidybyte.core.media.api.CleanupTool
import com.sakshammittal.tidybyte.core.media.api.SwipeFilter
import com.sakshammittal.tidybyte.feature.storage.DASHBOARD_LIST_TAG
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

@RunWith(AndroidJUnit4::class)
class DeepLinkNavigationTest {
    // MainActivity hosts the rule so one test can also drive its onNewIntent path.
    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

    private class FakeSession(override var needsDeletionDecision: Boolean) : GatedSession {
        var reviews = 0

        override fun requestDeletionReview() {
            reviews++
        }
    }

    private val gate = SessionGate()
    private lateinit var navigator: Navigator

    private fun text(id: Int) = composeRule.activity.getString(id)

    private fun setShell() {
        composeRule.runOnUiThread {
            composeRule.activity.setContent {
                androidx.compose.runtime.CompositionLocalProvider(com.sakshammittal.tidybyte.app.LocalAppContainer provides (composeRule.activity.application as com.sakshammittal.tidybyte.app.TidyApplication).container) {
                    TidyTheme { RootScaffold(rememberNavigator(gate).also { navigator = it }) }
                }
            }
        }
        composeRule.waitForIdle()
    }

    private fun open(uri: String) {
        val link = requireNotNull(DeepLink.parse(uri)) { uri }
        composeRule.runOnIdle { navigator.handle(link) }
        composeRule.waitForIdle()
    }

    private fun stack(tab: Tab) = navigator.state.stacks.getValue(tab).toList()

    private fun assertShows(title: String) = composeRule.onAllNodesWithText(title).onFirst().assertIsDisplayed()

    @Test
    fun topLevelFormsLandOnTheirTabAndScreen() {
        setShell()
        composeRule.runOnIdle { navigator.push(Route.SwipeSession(SwipeFilter.AllMedia, null)) }

        open("tidybyte://storage")
        composeRule.runOnIdle {
            assertEquals(Tab.Storage, navigator.state.selected)
            assertEquals(listOf<Route>(Route.Swipe), stack(Tab.Swipe))
            assertEquals(listOf<Route>(Route.Storage), stack(Tab.Storage))
        }
        storageSavingsRow() // Waits until the row is scrolled into view and displayed.

        open("tidybyte://activity")
        composeRule.runOnIdle {
            assertEquals(Tab.Storage, navigator.state.selected)
            assertEquals(listOf(Route.Storage, Route.Activity), stack(Tab.Storage))
        }
        assertShows(text(R.string.activity_savings))

        open("tidybyte://cleanup")
        composeRule.runOnIdle {
            assertEquals(Tab.Cleanup, navigator.state.selected)
            assertEquals(listOf<Route>(Route.Cleanup), stack(Tab.Cleanup))
        }
        composeRule.onNodeWithText(text(R.string.duplicates)).assertIsDisplayed()

        open("tidybyte://swipe")
        composeRule.runOnIdle {
            assertEquals(Tab.Swipe, navigator.state.selected)
            assertEquals(listOf<Route>(Route.Swipe), stack(Tab.Swipe))
        }
    }

    @Test
    fun everyToolLinkOpensThatTool() {
        setShell()
        CleanupTool.entries.forEach { tool ->
            open("tidybyte://cleanup/${tool.key}")
            composeRule.runOnIdle {
                assertEquals(tool.name, Tab.Cleanup, navigator.state.selected)
                assertEquals(tool.name, listOf(Route.Cleanup, Route.Tool(tool)), stack(Tab.Cleanup))
            }
            assertShows(text(tool.titleRes))
        }
    }

    @Test
    fun theSameToolLinkTwiceKeepsOneEntry() {
        setShell()
        open("tidybyte://cleanup/duplicates")
        open("tidybyte://cleanup/duplicates")
        composeRule.runOnIdle { assertEquals(listOf(Route.Cleanup, Route.Tool(CleanupTool.Duplicates)), stack(Tab.Cleanup)) }
    }

    @Test
    fun linkIsParkedWhileTheGateIsActiveThenDeliveredOnBack() {
        val session = FakeSession(needsDeletionDecision = true)
        gate.active = session
        setShell()
        composeRule.runOnIdle { navigator.push(Route.SwipeSession(SwipeFilter.AllMedia, null)) }

        open("tidybyte://cleanup/duplicates")

        composeRule.runOnIdle {
            assertEquals(1, session.reviews)
            assertEquals(DeepLink.Tool(CleanupTool.Duplicates), gate.parked)
            // The exit dialog lives on the session's screen, which is already on screen: the tab does not change.
            assertEquals(Tab.Swipe, navigator.state.selected)
            assertEquals(listOf<Route>(Route.Cleanup), stack(Tab.Cleanup))
        }

        // The user discards the marks; the session pops itself.
        session.needsDeletionDecision = false
        composeRule.runOnIdle { navigator.pop() }
        composeRule.waitForIdle()

        composeRule.runOnIdle {
            assertEquals(Tab.Cleanup, navigator.state.selected)
            assertEquals(listOf(Route.Cleanup, Route.Tool(CleanupTool.Duplicates)), stack(Tab.Cleanup))
            assertEquals(listOf<Route>(Route.Swipe), stack(Tab.Swipe))
            assertNull(gate.parked)
        }
        assertShows(text(R.string.duplicates))
    }

    @Test
    fun parkedLinkWaitsUntilTheGateClears() {
        val session = FakeSession(needsDeletionDecision = true)
        gate.active = session
        setShell()

        open("tidybyte://storage")
        composeRule.runOnIdle {
            navigator.replayParked()
            assertEquals(Tab.Swipe, navigator.state.selected)
            assertEquals(DeepLink.Storage, gate.parked)
        }

        session.needsDeletionDecision = false
        composeRule.runOnIdle { navigator.replayParked() }
        composeRule.runOnIdle {
            assertEquals(Tab.Storage, navigator.state.selected)
            assertNull(gate.parked)
        }
    }

    @Test
    fun activityLinkIsParkedWhileMarksWait() {
        // Storage decks push a session onto the Storage stack; resetting it for Activity would drop the marks (SAFE-15).
        val session = FakeSession(needsDeletionDecision = true)
        val deck = Route.SwipeSession(SwipeFilter.Custom("keys"), null)
        setShell()
        composeRule.runOnIdle {
            navigator.select(Tab.Storage)
            navigator.push(deck)
        }
        composeRule.waitForIdle()
        gate.active = session

        open("tidybyte://activity")

        composeRule.runOnIdle {
            assertEquals(1, session.reviews)
            assertEquals(DeepLink.Activity, gate.parked)
            assertEquals(Tab.Storage, navigator.state.selected)
            assertEquals(listOf(Route.Storage, deck), stack(Tab.Storage))
        }
    }

    @Test
    fun aParkedLinkKeepsTheTabOfTheSessionWithMarks() {
        // An unmarked session on Swipe and a marked one on Cleanup: the dialog must show on Cleanup, not switch to Swipe.
        val marked = FakeSession(needsDeletionDecision = true)
        val idle = Route.SwipeSession(SwipeFilter.AllMedia, null)
        val review = Route.SwipeSession(SwipeFilter.Custom("keys"), null)
        setShell()
        composeRule.runOnIdle {
            navigator.push(idle)
            navigator.select(Tab.Cleanup)
            navigator.push(review)
        }
        composeRule.waitForIdle()
        gate.active = marked

        open("tidybyte://cleanup")

        composeRule.runOnIdle {
            assertEquals(1, marked.reviews)
            assertEquals(DeepLink.CleanupHome, gate.parked)
            assertEquals(Tab.Cleanup, navigator.state.selected)
            assertEquals(listOf(Route.Cleanup, review), stack(Tab.Cleanup))
            assertEquals(listOf(Route.Swipe, idle), stack(Tab.Swipe))
        }
    }

    @Test
    fun tabTapDropsTheParkedLink() {
        val session = FakeSession(needsDeletionDecision = true)
        gate.active = session
        setShell()

        open("tidybyte://storage")
        composeRule.runOnIdle { navigator.select(Tab.Settings) }
        session.needsDeletionDecision = false
        composeRule.runOnIdle { navigator.replayParked() }

        composeRule.runOnIdle {
            assertEquals(Tab.Settings, navigator.state.selected)
            assertNull(gate.parked)
        }
    }

    @Test
    fun aTabTapWithUnconfirmedMarksOpensTheExitDialogAndStays() {
        val session = FakeSession(needsDeletionDecision = true)
        gate.active = session
        setShell()
        composeRule.runOnIdle {
            navigator.push(Route.SwipeSession(SwipeFilter.AllMedia, null))
            navigator.select(Tab.Storage)
            assertEquals(1, session.reviews)
            assertEquals(Tab.Swipe, navigator.state.selected)
        }
        session.needsDeletionDecision = false
        composeRule.runOnIdle {
            navigator.select(Tab.Storage)
            assertEquals(1, session.reviews)
            assertEquals(Tab.Storage, navigator.state.selected)
        }
    }

    @Test
    fun mainActivityRoutesANewIntent() {
        // The app's root access gate (AND-06) shows the tool only with library access.
        val container = (composeRule.activity.application as TidyApplication).container
        // First run shows onboarding (AND-43). Finish it the way the app does: write the flag off the main thread (the
        // activity reads the same store on it), then wait for the onboarding page to go.
        val onboarding = { composeRule.onAllNodesWithText(text(R.string.skip)).fetchSemanticsNodes().isNotEmpty() }
        composeRule.waitUntil(5_000) { onboarding() }
        container.appScope.launch { container.preferences.set(PrefKeys.hasCompletedOnboarding, true) }
        composeRule.waitUntil(5_000) { !onboarding() }
        shadowOf(composeRule.activity.application).grantPermissions(*container.access.mediaPermissions.toTypedArray())
        composeRule.runOnUiThread { container.access.refresh() }
        composeRule.waitForIdle()
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse("tidybyte://cleanup/screenshots"))
        composeRule.runOnUiThread {
            InstrumentationRegistry.getInstrumentation().callActivityOnNewIntent(composeRule.activity, intent)
        }
        composeRule.waitForIdle()
        assertShows(text(R.string.screenshots))
    }

    /** The Storage dashboard's "Your savings" row, scrolled into view: the list is lazy and loads after the tab opens. */
    private fun storageSavingsRow(): SemanticsNodeInteraction {
        // The list exists before its rows do: the dashboard fills from flows on another dispatcher. Retry the scroll.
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
