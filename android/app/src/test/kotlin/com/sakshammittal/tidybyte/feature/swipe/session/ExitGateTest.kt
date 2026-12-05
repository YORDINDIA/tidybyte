package com.sakshammittal.tidybyte.feature.swipe.session

import android.content.Context
import android.graphics.Bitmap
import androidx.activity.BackEventCompat
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sakshammittal.tidybyte.R
import com.sakshammittal.tidybyte.app.navigation.DeepLink
import com.sakshammittal.tidybyte.app.navigation.SessionGate
import com.sakshammittal.tidybyte.core.designsystem.theme.TidyTheme
import com.sakshammittal.tidybyte.fakes.FakeMediaMutations.Call
import com.sakshammittal.tidybyte.fakes.FakeThumbnailLoader
import com.sakshammittal.tidybyte.fakes.mediaItem
import com.sakshammittal.tidybyte.feature.swipe.deck.DeckAction
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith

/**
 * SAFE-15 and SWIPE-02 on the session side: Back, predictive back and a tab tap (through [SessionGate.active]) open
 * the exit dialog while marks wait. A parked link replays after each dialog option except Cancel. The app side (the
 * Navigator gating a tab tap) is tested with the app wiring.
 */
@RunWith(AndroidJUnit4::class)
class ExitGateTest {
    @get:Rule val composeRule = createAndroidComposeRule<ComponentActivity>()
    @get:Rule val temp = TemporaryFolder()

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val library = (1L..3L).map { mediaItem(it, dateTakenMs = (10 - it) * 1000) }
    private val scope = CoroutineScope(SupervisorJob())
    private val loader = FakeThumbnailLoader(thumbnail = { Bitmap.createBitmap(4, 3, Bitmap.Config.ARGB_8888).asImageBitmap() })
    private val gate = SessionGate()
    private val replayed = mutableListOf<DeepLink>()
    private var exits = 0
    private var showing by mutableStateOf(true)
    private lateinit var h: SessionHarness
    private lateinit var vm: SwipeSessionViewModel

    @After fun tearDown() {
        if (::vm.isInitialized) vm.viewModelScope.cancel()
        scope.cancel()
        if (::h.isInitialized) h.close()
    }

    private fun text(id: Int) = context.getString(id)
    private fun plural(id: Int, count: Int) = context.resources.getQuantityString(id, count, count)

    /** The session as the app hosts it: its exit pops (which replays a parked link), and the gate knows it. */
    private fun open(marks: Int = 1) {
        h = SessionHarness(scope, library, temp.newFolder())
        vm = h.session()
        composeRule.setContent {
            TidyTheme {
                if (showing) {
                    SwipeSession(
                        vm, h.media, loader,
                        onExit = {
                            exits++
                            gate.takeParked()?.let(replayed::add)
                        },
                        gate = gate,
                        onReplayParked = { gate.takeParked()?.let(replayed::add) },
                    )
                }
            }
        }
        composeRule.awaitMain { vm.upcoming != null && vm.settings.value != null }
        repeat(marks) { act { decide(top, DeckAction.Delete) } }
    }

    private fun act(block: SwipeSessionViewModel.() -> Unit) {
        composeRule.runOnIdle { vm.block() }
        var written = false
        scope.launch(Dispatchers.Main) {
            vm.idle()
            written = true
        }
        composeRule.awaitMain { written }
    }

    private fun dialogShown() = composeRule.onAllNodes(hasText(text(R.string.keep_all_items))).fetchSemanticsNodes().isNotEmpty()

    private fun back() = composeRule.runOnUiThread { composeRule.activity.onBackPressedDispatcher.onBackPressed() }

    @Test
    fun backWithMarksOpensTheDialog() {
        open()
        back()
        composeRule.onNodeWithText(plural(R.plurals.n_item_marked_for_deletion, 1)).assertIsDisplayed()
        composeRule.onNodeWithText(text(R.string.keep_for_later)).assertIsDisplayed()
        assertEquals(0, exits)
    }

    @Test
    fun predictiveBackWithMarksOpensTheDialogOnlyWhenTheGestureCommits() {
        open()
        val dispatcher = composeRule.activity.onBackPressedDispatcher
        composeRule.runOnUiThread {
            dispatcher.dispatchOnBackStarted(BackEventCompat(0f, 400f, 0f, BackEventCompat.EDGE_LEFT))
            dispatcher.dispatchOnBackProgressed(BackEventCompat(120f, 400f, 0.5f, BackEventCompat.EDGE_LEFT))
            dispatcher.dispatchOnBackCancelled()
        }
        composeRule.waitForIdle()
        assertFalse(dialogShown())
        composeRule.runOnUiThread {
            dispatcher.dispatchOnBackStarted(BackEventCompat(0f, 400f, 0f, BackEventCompat.EDGE_LEFT))
            dispatcher.dispatchOnBackProgressed(BackEventCompat(200f, 400f, 0.8f, BackEventCompat.EDGE_LEFT))
            dispatcher.onBackPressed()
        }
        composeRule.waitForIdle()
        assertTrue(dialogShown())
        assertEquals(0, exits)
    }

    @Test
    fun theSessionRegistersWithTheGateAndATabTapAsksIt() {
        open()
        composeRule.runOnIdle {
            assertSame(vm, gate.active)
            assertTrue(gate.active!!.needsDeletionDecision)
            // What Navigator.select does for a tab tap away from the session.
            gate.active!!.requestDeletionReview()
        }
        composeRule.onNodeWithText(text(R.string.keep_for_later)).assertIsDisplayed()
        composeRule.runOnIdle { showing = false }
        composeRule.runOnIdle { assertNull(gate.active) }
    }

    @Test
    fun noMarksNeedNoDecisionAndBackLeaves() {
        open(marks = 0)
        composeRule.runOnIdle { assertFalse(gate.parkIfNeeded(DeepLink.Storage)) }
        back()
        composeRule.awaitMain { exits == 1 }
        assertFalse(dialogShown())
    }

    private fun parkStorage() {
        composeRule.runOnIdle { assertTrue(gate.parkIfNeeded(DeepLink.Storage)) }
        composeRule.onNodeWithText(text(R.string.keep_for_later)).assertIsDisplayed()
        assertTrue(replayed.isEmpty())
    }

    @Test
    fun aParkedLinkReplaysAfterDelete() {
        open()
        parkStorage()
        composeRule.onNodeWithText(plural(R.plurals.delete_n_item, 1)).performClick()
        composeRule.awaitMain { replayed == listOf(DeepLink.Storage) }
        assertEquals(Call.Trash(setOf(library[0].key)), h.mutations.calls.first())
        // Delete after Back stays on the session, so the Restore snackbar can show.
        assertEquals(0, exits)
    }

    @Test
    fun aParkedLinkReplaysAfterKeepForLater() {
        open()
        parkStorage()
        composeRule.onNodeWithText(text(R.string.keep_for_later)).performClick()
        composeRule.awaitMain { replayed == listOf(DeepLink.Storage) }
        assertEquals(listOf(library[0].key), vm.pending)
        assertFalse(vm.needsDeletionDecision)
    }

    @Test
    fun aParkedLinkReplaysAfterKeepAll() {
        open()
        parkStorage()
        composeRule.onNodeWithText(text(R.string.keep_all_items)).performClick()
        composeRule.awaitMain { replayed == listOf(DeepLink.Storage) }
        assertTrue(vm.pending.isEmpty())
        assertTrue(h.mutations.calls.none { it is Call.Trash })
    }

    @Test
    fun cancelDropsTheParkedLinkSoALaterDeleteDoesNotReplayIt() {
        open()
        parkStorage()
        composeRule.onNodeWithText(text(R.string.cancel)).performClick()
        composeRule.runOnIdle {
            assertNull(gate.parked.value)
            assertFalse(dialogShown())
        }
        // Later the user deletes the marks from the review screen.
        act { requestExit() }
        composeRule.onNodeWithText(plural(R.plurals.delete_n_item, 1)).performClick()
        composeRule.awaitMain { vm.pending.isEmpty() && !vm.committing }
        assertTrue(replayed.isEmpty())
        assertEquals(0, exits)
    }

    @Test
    fun aTabTapDropsTheParkedLink() {
        open()
        parkStorage()
        // Navigator.select clears the parked link before anything else.
        composeRule.runOnIdle { gate.clearParked() }
        composeRule.onNodeWithText(text(R.string.keep_all_items)).performClick()
        composeRule.awaitMain { exits == 1 }
        assertTrue(replayed.isEmpty())
    }
}
