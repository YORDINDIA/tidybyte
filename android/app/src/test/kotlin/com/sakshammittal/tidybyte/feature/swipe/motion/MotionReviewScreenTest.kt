package com.sakshammittal.tidybyte.feature.swipe.motion

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sakshammittal.tidybyte.R
import com.sakshammittal.tidybyte.app.navigation.DeepLink
import com.sakshammittal.tidybyte.app.navigation.SessionGate
import com.sakshammittal.tidybyte.core.analysis.api.MotionPhotoInfo
import com.sakshammittal.tidybyte.core.data.db.TidyDatabase
import com.sakshammittal.tidybyte.core.designsystem.theme.TidyTheme
import com.sakshammittal.tidybyte.core.work.compression.CompressionRunner
import com.sakshammittal.tidybyte.fakes.FakeAnalysisEngine
import com.sakshammittal.tidybyte.fakes.FakeMediaRepository
import com.sakshammittal.tidybyte.fakes.FakeThumbnailLoader
import com.sakshammittal.tidybyte.fakes.mediaItem
import com.sakshammittal.tidybyte.feature.swipe.session.awaitMain
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The Motion review screen on its ViewModel: the notice snackbar and the exit dialog with a parked link. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [30], qualifiers = "w412dp-h915dp-xhdpi")
class MotionReviewScreenTest {
    @get:Rule val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val library = (1L..3L).map { mediaItem(it, "PXL_$it.MP.jpg") }
    private val keys = library.map { it.key }
    private val info = MotionPhotoInfo(videoOffsetFromEnd = 3_200_000, videoLength = 3_200_000, presentationTimestampUs = 0)
    private val scope = CoroutineScope(SupervisorJob())
    private val db = Room.inMemoryDatabaseBuilder(context, TidyDatabase::class.java).allowMainThreadQueries().build()
    private val gate = SessionGate()
    private lateinit var vm: MotionReviewViewModel

    @After fun tearDown() {
        if (::vm.isInitialized) vm.viewModelScope.cancel()
        scope.cancel()
        db.close()
    }

    private fun open(thumbnails: FakeThumbnailLoader) {
        vm = MotionReviewViewModel(
            SavedStateHandle(), keys, FakeMediaRepository(library), db.deck(),
            FakeAnalysisEngine().apply { keys.forEach { motionPhotos[it] = info } },
            excluded = { emptySet() }, start = { _, _ -> CompressionRunner.Start.Started }, appScope = scope,
        )
        composeRule.setContent {
            TidyTheme {
                MotionReviewScreen(vm, thumbnails, onExit = {}, reduceMotion = true, hapticsEnabled = false, gate = gate)
            }
        }
        composeRule.awaitMain { vm.state.value != null }
    }

    @Test fun aRefusedConvertExplainsItselfAndTheNoticeStays() {
        // The photo never loads, so Convert stays off (SAFE-02).
        open(FakeThumbnailLoader())
        composeRule.mainClock.autoAdvance = false
        composeRule.runOnIdle { assertNull(vm.decide(convert = true)) }
        composeRule.mainClock.advanceTimeBy(1_000)
        // Android's backward action is Keep: the notice does not name a Skip the screen does not have.
        composeRule.onNodeWithText(context.getString(R.string.swipe_motion_keep_it_convert_off)).assertIsDisplayed()
        composeRule.mainClock.autoAdvance = true
    }

    @Test fun cancelInTheExitDialogDropsTheParkedLink() {
        open(FakeThumbnailLoader(thumbnail = { ImageBitmap(8, 8) }))
        composeRule.awaitMain { keys[0] in vm.shownKeys.value }
        composeRule.runOnIdle { vm.decide(convert = true) }
        composeRule.awaitMain { vm.needsDeletionDecision }

        composeRule.runOnIdle { assertTrue(gate.parkIfNeeded(DeepLink.Storage)) }
        composeRule.onNodeWithText(context.getString(R.string.cancel)).performClick()
        composeRule.waitForIdle()

        // Cancel is a choice to stay: the link must not replay when the screen later exits.
        assertFalse(vm.confirmExit.value)
        assertNull(gate.parked)
        assertEquals(listOf(keys[0]), vm.state.value!!.markedIds)
    }
}
