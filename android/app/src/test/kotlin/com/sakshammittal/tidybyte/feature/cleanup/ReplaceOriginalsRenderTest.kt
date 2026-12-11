package com.sakshammittal.tidybyte.feature.cleanup

import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.ListenableWorker
import androidx.work.testing.TestListenableWorkerBuilder
import com.sakshammittal.tidybyte.R
import com.sakshammittal.tidybyte.core.designsystem.theme.Appearance
import com.sakshammittal.tidybyte.core.designsystem.theme.TidyTheme
import com.sakshammittal.tidybyte.core.work.compression.CompressionProgress
import com.sakshammittal.tidybyte.core.work.compression.CompressionProgress.Phase
import com.sakshammittal.tidybyte.core.work.compression.CompressionWorker
import com.sakshammittal.tidybyte.feature.cleanup.common.OriginalsKeptDialog
import com.sakshammittal.tidybyte.feature.cleanup.common.ReplaceOriginalsNotice
import com.sakshammittal.tidybyte.feature.cleanup.common.previewProgress
import com.sakshammittal.tidybyte.feature.cleanup.common.replaceOriginalsExplainer
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** AND-33: the two notice composables in light, dark, Arabic and 200 % font, the notification text, and the worker. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [30], qualifiers = "w412dp-h915dp-xhdpi")
class ReplaceOriginalsRenderTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val context = ApplicationProvider.getApplicationContext<Context>()

    private fun string(id: Int, vararg args: Any) = context.getString(id, *args)

    private fun render(appearance: Appearance) {
        val clicks = mutableListOf<String>()
        var explainer = ""
        composeRule.setContent {
            TidyTheme(appearance) {
                Column {
                    ReplaceOriginalsNotice(previewProgress(Phase.Copying))
                    ReplaceOriginalsNotice(previewProgress(Phase.Confirming))
                    explainer = replaceOriginalsExplainer(string(R.string.a_new_smaller_copy_of_each_photo), string(R.string.the_original_photos))
                }
                OriginalsKeptDialog(3, { clicks += "try" }, { clicks += "remove" }, { clicks += "keep" })
            }
        }
        composeRule.onNodeWithText(string(R.string.step_1_of_2_saving_copy_n_of_n, 3, 5)).assertIsDisplayed()
        composeRule.onNodeWithText(string(R.string.platform_step_2_of_2_confirm_in_the_ios_alert_to_delete_the_originals)).assertIsDisplayed()
        assertTrue(explainer, string(R.string.the_original_photos) in explainer)
        composeRule.onNodeWithText(context.resources.getQuantityString(R.plurals.cleanup_n_originals_kept, 3, 3)).assertIsDisplayed()
        composeRule.onNodeWithText(string(R.string.your_new_copies_are_saved_nothing_was_lost_try_again_to_de_2)).assertIsDisplayed()
        composeRule.onNodeWithText(string(R.string.try_again)).performClick()
        composeRule.onNodeWithText(string(R.string.remove_copies)).performClick()
        composeRule.onNodeWithText(string(R.string.keep_both)).performClick()
        assertEquals(listOf("try", "remove", "keep"), clicks)
    }

    @Test fun light() = render(Appearance.Light)

    @Test fun dark() = render(Appearance.Dark)

    @Test @Config(qualifiers = "+ar") fun arabic() = render(Appearance.System)

    @Test @Config(fontScale = 2f) fun largeFont() = render(Appearance.Light)

    @Test
    fun theNotificationNamesTheStepAndCopyOnlyHasNoStep2() {
        val copyOnly = CompressionProgress(Phase.Copying, total = 4, replaceOriginals = false)
        assertEquals(string(R.string.work_saving_copy_n_of_n, 1, 4), CompressionWorker.stepText(context, copyOnly))
        assertEquals(string(R.string.step_1_of_2_saving_copy_n_of_n, 3, 5), CompressionWorker.stepText(context, previewProgress(Phase.Copying)))
        val info = CompressionWorker.foregroundInfo(context, previewProgress(Phase.Confirming))
        assertEquals(CompressionWorker.SERVICE_TYPE, info.foregroundServiceType)
        assertEquals(
            string(R.string.platform_step_2_of_2_confirm_in_the_ios_alert_to_delete_the_originals),
            info.notification.extras.getCharSequence("android.text").toString(),
        )
        assertEquals(string(R.string.compressing_photos), info.notification.extras.getCharSequence("android.title").toString())
    }

    /** After a process death the worker finds no batch: it ends at once and never starts the foreground service. */
    @Test
    fun theWorkerEndsWhenNoBatchRuns() = runBlocking {
        val result = TestListenableWorkerBuilder<CompressionWorker>(context).build().doWork()
        assertEquals(ListenableWorker.Result.success(), result)
    }
}
