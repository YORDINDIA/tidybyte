package com.sakshammittal.tidybyte.feature.swipe.deck

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sakshammittal.tidybyte.R
import com.sakshammittal.tidybyte.core.designsystem.theme.Appearance
import com.sakshammittal.tidybyte.core.designsystem.theme.TidyTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** AND-43: the first-run gesture demo. Its labels always show; motion off keeps the card still; RTL mirrors it. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [30], qualifiers = "w360dp-h640dp-xhdpi")
class GesturePreviewTest {
    @get:Rule val composeRule = createComposeRule()

    private val outDir: File? = System.getenv("TIDY_SCREENSHOTS")?.let(::File)?.also { it.mkdirs() }
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val labels = listOf(R.string.delete_2, R.string.add_to_album, R.string.keep_2)

    private fun show(reduced: Boolean, appearance: Appearance = Appearance.System, rtl: Boolean = false, size: DpSize? = null) {
        composeRule.setContent {
            val direction = if (rtl) LayoutDirection.Rtl else LocalLayoutDirection.current
            CompositionLocalProvider(LocalLayoutDirection provides direction) {
                TidyTheme(appearance) {
                    Surface(Modifier.fillMaxSize()) {
                        Box(Modifier.padding(24.dp), contentAlignment = Alignment.Center) {
                            SwipeGesturePreview(reduced = reduced, modifier = Modifier.testTag("frame").then(size?.let { Modifier.size(it) } ?: Modifier))
                        }
                    }
                }
            }
        }
    }

    private fun label(id: Int) = composeRule.onNodeWithText(context.getString(id))

    private fun save(name: String) {
        val dir = outDir ?: return
        composeRule.waitForIdle()
        val bitmap = composeRule.onRoot().captureToImage().asAndroidBitmap()
        File(dir, "gesture_$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test
    fun withMotionOffEveryLabelShows() {
        show(reduced = true)
        labels.forEach { label(it).assertIsDisplayed() }
    }

    private fun frame() = composeRule.onRoot().captureToImage().asAndroidBitmap()

    private fun changedPixels(a: Bitmap, b: Bitmap): Int {
        var changed = 0
        for (y in 0 until a.height step 4) for (x in 0 until a.width step 4) if (a.getPixel(x, y) != b.getPixel(x, y)) changed++
        return changed
    }

    /**
     * The loop moves the card and never hides a label. The test clock cancels infinite animations while it advances on
     * its own, so it is paused before the first frame. Frames at the delete, album and keep holds go to TIDY_SCREENSHOTS.
     */
    private fun loops(name: String, rtl: Boolean, size: DpSize? = null) {
        composeRule.mainClock.autoAdvance = false
        show(reduced = false, rtl = rtl, size = size)
        composeRule.mainClock.advanceTimeByFrame()
        val rest = frame()
        listOf(1600L to "delete", 3800L to "album", 6000L to "keep").fold(0L) { at, (time, gesture) ->
            composeRule.mainClock.advanceTimeBy(time - at)
            labels.forEach { label(it).assertIsDisplayed() }
            val box = composeRule.onNodeWithTag("frame").getBoundsInRoot()
            size?.let { assertEquals("frame height", it.height.value.toDouble(), (box.bottom - box.top).value.toDouble(), 0.5) }
            labels.forEach { assertTrue("$gesture: label $it leaves the frame", label(it).getUnclippedBoundsInRoot().bottom <= box.bottom) }
            val held = frame()
            assertTrue("the card did not move for $gesture", changedPixels(rest, held) > 200)
            outDir?.let { dir -> File(dir, "gesture_motion_${name}_$gesture.png").outputStream().use { held.compress(Bitmap.CompressFormat.PNG, 100, it) } }
            time
        }
        // With the clock running again the test policy stops the loop, so teardown finds the screen idle.
        composeRule.mainClock.autoAdvance = true
        composeRule.waitForIdle()
    }

    @Test fun withMotionOnTheCardMovesAndTheLabelsStay() = loops("ltr", rtl = false)

    @Test @Config(qualifiers = "+ar") fun withMotionOnInArabicTheCardMovesAndTheLabelsStay() = loops("ar", rtl = true)

    /** In RTL the delete gesture points to the end, so its label sits on the right. */
    @Test
    fun rtlPutsDeleteOnTheRight() {
        show(reduced = true, rtl = true)
        val delete = label(R.string.delete_2).getUnclippedBoundsInRoot().left
        val keep = label(R.string.keep_2).getUnclippedBoundsInRoot().left
        assertTrue("delete $delete, keep $keep", delete > keep)
    }

    /** A short frame scales the card down, so the labels stay in the frame and the stamps keep their size. */
    @Test fun aShortFrameKeepsTheLabelsInside() = loops("short", rtl = false, size = DpSize(300.dp, 240.dp))

    private fun renders(name: String, appearance: Appearance) {
        show(reduced = true, appearance = appearance)
        labels.forEach { label(it).assertIsDisplayed() }
        save(name)
    }

    @Test fun rendersLight() = renders("light", Appearance.Light)

    @Test fun rendersDark() = renders("dark", Appearance.Dark)

    @Test @Config(qualifiers = "+ar") fun rendersArabic() = renders("ar", Appearance.System)

    @Test @Config(fontScale = 2f) fun rendersLargeFont() = renders("font200", Appearance.Light)
}
