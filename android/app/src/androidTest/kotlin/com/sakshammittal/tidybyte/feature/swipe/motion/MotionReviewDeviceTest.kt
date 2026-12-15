package com.sakshammittal.tidybyte.feature.swipe.motion

import android.content.Intent
import android.net.Uri
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sakshammittal.tidybyte.R
import com.sakshammittal.tidybyte.app.MainActivity
import com.sakshammittal.tidybyte.app.TidyApplication
import com.sakshammittal.tidybyte.core.data.db.CompressionOutcome
import com.sakshammittal.tidybyte.core.media.api.MediaQueries
import com.sakshammittal.tidybyte.spike.Spike
import com.sakshammittal.tidybyte.testing.onboardedRule
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.rules.TestRule
import org.junit.runner.RunWith
import java.io.File

/** Actual navigation, MediaStore Motion Photo, mark/resume, still creation and keep-original behavior. */
@RunWith(AndroidJUnit4::class)
class MotionReviewDeviceTest {
    private val compose = createAndroidComposeRule<MainActivity>()

    @get:Rule
    val rules: TestRule = RuleChain.outerRule(onboardedRule()).around(compose)

    private val container get() = (Spike.ctx.applicationContext as TidyApplication).container

    @Test
    fun reviewKeepsTheOriginalAndSavesOneStillOnlyAfterConvertNow() {
        val original = runBlocking {
            container.media.query(MediaQueries.photos).single {
                it.relativePath == "DCIM/TBSeed/MotionPhotos/" && MediaQueries.isMotionPhoto(it)
            }
        }
        compose.runOnUiThread {
            val activity = compose.activity
            activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("tidybyte://cleanup/motionPhotos"), activity, MainActivity::class.java))
        }
        tap(R.string.review_with_swipe)
        val convert = hasRole(Role.Button) and label(R.string.convert) and isEnabled()
        await(convert)
        screenshot("motion-01-review-deck")
        tap(R.string.swipe_play_motion)
        await(hasTestTag("motion_review_playing_frame"))
        screenshot("motion-04-card-playback")
        compose.onNode(hasText(Spike.ctx.getString(R.string.close)) and hasAnyAncestor(isDialog())).performClick()
        compose.onNode(convert).performClick()

        val originalsSwitch = hasRole(Role.Switch) and label(R.string.delete_originals)
        await(originalsSwitch)
        compose.onNode(originalsSwitch).assertIsOff().performClick().assertIsOn().performClick().assertIsOff()
        val marked = compose.onNode(hasRole(Role.Checkbox))
        marked.assertIsOn().performClick().assertIsOff()
        compose.onNode(label(R.string.convert_now)).assertIsNotEnabled()
        marked.performClick().assertIsOn()
        screenshot("motion-02-confirm-still")

        // Close must show a decision, and cancel must not leave. Keep for Later stores the mark without converting.
        tap(R.string.close)
        val dialog = hasAnyAncestor(isDialog())
        await(label(R.string.cancel) and dialog)
        screenshot("motion-05-exit-confirm")
        compose.onNode(label(R.string.cancel) and dialog).performClick()
        marked.assertIsOn()
        tap(R.string.close)
        compose.onNode(label(R.string.keep_for_later) and dialog).performClick()
        assertTrue(runBlocking { container.db.compression().history().first().none { it.originalKey == original.key } })
        tap(R.string.review_with_swipe)
        await(originalsSwitch)
        compose.onNode(originalsSwitch).assertIsOff()
        compose.onNode(hasRole(Role.Checkbox)).assertIsOn()
        tap(R.string.convert_now)

        val record = runBlocking {
            withTimeout(90_000) {
                container.db.compression().history().first { records ->
                    records.any { it.originalKey == original.key && it.outcome != CompressionOutcome.Pending }
                }.single { it.originalKey == original.key }
            }
        }
        assertFalse(record.deletesOriginal)
        assertNotNull(record.replacementKey)
        assertTrue(record.compressedSizeBytes in 1L until original.sizeBytes)
        runBlocking {
            val replacementKey = requireNotNull(record.replacementKey)
            val found = container.media.items(listOf(original.key, replacementKey))
            assertNotNull("original is still visible and not in trash", found[original.key])
            assertNotNull("the still is visible in MediaStore", found[replacementKey])
            assertTrue("the still has no motion", container.analysis.motionPhoto(found.getValue(replacementKey)) == null)
        }
        await(label(R.string.original_kept_both_versions_in_your_library))
        compose.onNode(label(R.string.platform_convert_all_live_photos)).assertDoesNotExist()
        screenshot("motion-03-after-conversion")
    }

    private fun hasRole(role: Role) = SemanticsMatcher.expectValue(SemanticsProperties.Role, role)
    private fun label(id: Int) = Spike.ctx.getString(id).let { hasText(it) or hasContentDescription(it) }
    private fun await(matcher: SemanticsMatcher) = compose.waitUntil(30_000) {
        compose.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty()
    }
    private fun tap(id: Int) {
        val target = label(id) and isEnabled()
        await(target)
        compose.onNode(target).performClick()
    }
    private fun screenshot(name: String) {
        compose.waitForIdle()
        assertTrue("could not capture $name", Spike.device.takeScreenshot(File(Spike.outDir, "$name.png")))
    }

    companion object {
        @BeforeClass
        @JvmStatic
        fun grantMediaRead() = Spike.grantMediaRead()
    }
}
