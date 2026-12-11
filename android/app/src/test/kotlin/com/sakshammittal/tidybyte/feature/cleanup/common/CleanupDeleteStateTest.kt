package com.sakshammittal.tidybyte.feature.cleanup.common

import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sakshammittal.tidybyte.R
import com.sakshammittal.tidybyte.core.designsystem.component.TidySnackbarHost
import com.sakshammittal.tidybyte.core.designsystem.theme.TidyTheme
import com.sakshammittal.tidybyte.core.media.api.CleanupTool
import com.sakshammittal.tidybyte.core.media.api.MediaItem
import com.sakshammittal.tidybyte.core.media.api.MediaMutations
import com.sakshammittal.tidybyte.core.media.api.MediaRepository
import com.sakshammittal.tidybyte.core.media.delete.CleanupDeleteFlow
import com.sakshammittal.tidybyte.core.media.delete.DeleteOutcome
import com.sakshammittal.tidybyte.fakes.FakeAccessRepository
import com.sakshammittal.tidybyte.fakes.FakeCleanupLedger
import com.sakshammittal.tidybyte.fakes.FakeMediaMutations
import com.sakshammittal.tidybyte.fakes.FakeMediaRepository
import com.sakshammittal.tidybyte.fakes.mediaItem
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * AND-21: the delete runs in the app scope, so a screen that goes away during the system dialog loses nothing. The
 * ledger credits the batch, and the next screen shows the outcome once.
 */
@RunWith(AndroidJUnit4::class)
class CleanupDeleteStateTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val items = (1L..3).map { mediaItem(it) }
    private val fake = FakeMediaMutations()
    private val consentOpen = CompletableDeferred<Unit>()
    private val answer = CompletableDeferred<Unit>()

    /** The system trash dialog stays open until [answer] completes. */
    private val mutations = object : MediaMutations by fake {
        override suspend fun trash(items: Collection<MediaItem>) = run {
            consentOpen.complete(Unit)
            answer.await()
            fake.trash(items)
        }
    }
    private val ledger = FakeCleanupLedger()
    private val flow = CleanupDeleteFlow(FakeMediaRepository(items), FakeAccessRepository(), mutations, ledger)
    private val state = CleanupDeleteState(flow, CleanupTool.Duplicates, appScope)
    private var shown by mutableStateOf(true)

    @After
    fun tearDown() = appScope.cancel()

    private fun string(id: Int, n: Int) = context.resources.getQuantityString(id, n, n)

    @Test
    fun aRecreatedScreenKeepsTheDialogTheRequestAndTheOutcome() {
        composeRule.setContent {
            TidyTheme {
                if (shown) {
                    val snackbar = remember { SnackbarHostState() }
                    Box(Modifier.fillMaxSize()) { TidySnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter)) }
                    CleanupDeleteEffects(state, snackbar)
                }
            }
        }
        composeRule.runOnIdle { state.request(items.take(2)) }

        // A rotation with the confirm dialog open: the dialog comes back.
        composeRule.runOnIdle { shown = false }
        composeRule.runOnIdle { shown = true }
        composeRule.onNode(isDialog()).assertIsDisplayed()
        composeRule.onNodeWithText(string(R.plurals.delete_n_item, 2)).performClick()

        // A rotation while the system dialog is open: the request goes on without a screen.
        composeRule.waitUntil(5_000) { consentOpen.isCompleted }
        composeRule.runOnIdle { shown = false }
        answer.complete(Unit)
        composeRule.waitUntil(5_000) { state.outcome != null }
        assertEquals(2, ledger.events.value.single().itemCount)

        // The new screen shows the outcome once, and its Restore sends that batch.
        composeRule.runOnIdle { shown = true }
        val moved = string(R.plurals.cleanup_moved_n_items_to_trash, 2)
        composeRule.waitUntil(5_000) { composeRule.onAllNodes(hasText(moved)).fetchSemanticsNodes().size == 1 }
        composeRule.onNodeWithText(context.getString(R.string.cleanup_restore)).performClick()
        composeRule.waitUntil(5_000) { fake.calls.size == 2 }
        assertEquals(FakeMediaMutations.Call.Restore(items.take(2).map { it.key }.toSet()), fake.calls[1])
        assertNull(state.outcome)

        composeRule.runOnIdle { shown = false }
        composeRule.runOnIdle { shown = true }
        composeRule.onNodeWithText(moved).assertDoesNotExist()
    }

    /** A failure before the trash request (a MediaStore read) sent nothing: every item stays marked, and the app lives on. */
    @Test
    fun aFailureBeforeTheTrashKeepsEveryItemMarked() {
        val broken = object : MediaRepository by FakeMediaRepository(items) {
            override suspend fun items(keys: Collection<String>): Map<String, MediaItem> = throw IllegalStateException("cursor")
            override suspend fun itemsForReconciliation(keys: Collection<String>): Map<String, MediaItem>? =
                throw IllegalStateException("cursor")
        }
        val state = CleanupDeleteState(CleanupDeleteFlow(broken, FakeAccessRepository(), fake, ledger), CleanupTool.Duplicates, appScope)
        state.request(items)
        state.confirm()
        composeRule.waitUntil(5_000) { state.outcome != null && !state.deleting }
        val outcome = checkNotNull(state.outcome)
        assertEquals(items.map { it.key }.toSet(), outcome.failed)
        assertTrue(outcome.credited.isEmpty())
        assertEquals(DeleteOutcome.Message.SomeFailed, outcome.message)
        assertTrue(fake.calls.isEmpty())
    }
}
