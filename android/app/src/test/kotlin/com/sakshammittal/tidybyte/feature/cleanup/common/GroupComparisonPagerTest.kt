package com.sakshammittal.tidybyte.feature.cleanup.common

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.LayoutDirection
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sakshammittal.tidybyte.R
import com.sakshammittal.tidybyte.core.analysis.image.Exposure
import com.sakshammittal.tidybyte.core.analysis.image.ImageQuality
import com.sakshammittal.tidybyte.core.analysis.image.REFERENCE_SHARP_VARIANCE
import com.sakshammittal.tidybyte.core.designsystem.theme.Appearance
import com.sakshammittal.tidybyte.core.designsystem.theme.TidyTheme
import com.sakshammittal.tidybyte.core.media.api.BlurSensitivity
import com.sakshammittal.tidybyte.fakes.FakeThumbnailLoader
import com.sakshammittal.tidybyte.fakes.mediaItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** AND-21: the group comparison pager (PRD §3.0, iOS `GroupComparisonView`). */
@RunWith(AndroidJUnit4::class)
class GroupComparisonPagerTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val items = (1L..3).map { mediaItem(it) }
    private var group by mutableStateOf(MediaGroup("g", items, items[1].key))
    private var selection by mutableStateOf(Selection.suggested(listOf(MediaGroup("g", items, items[1].key))))

    private fun show(appearance: Appearance = Appearance.System, withQuality: Boolean = false): LayoutDirection {
        lateinit var direction: LayoutDirection
        composeRule.setContent {
            TidyTheme(appearance) {
                direction = LocalLayoutDirection.current
                GroupComparisonPager(
                    group,
                    selection,
                    onSelectionChange = { selection = it },
                    onSetKeeper = { group = group.copy(keeperKey = it.key) },
                    thumbnails = FakeThumbnailLoader(),
                    quality = {
                        if (withQuality) ImageQuality(REFERENCE_SHARP_VARIANCE, Exposure(0.5f, 0f, 0f), BlurSensitivity.entries.first()) else null
                    },
                )
            }
        }
        return direction
    }

    private fun string(id: Int) = context.getString(id)
    private fun next() = composeRule.onNodeWithContentDescription(string(R.string.next)).performClick()
    private fun page(n: Int) = composeRule.onNodeWithText(context.getString(R.string.n_of_n, n, items.size))

    @Test
    fun pagesThroughTheGroupWithStatusAndMetadata() {
        assertEquals(LayoutDirection.Ltr, show(Appearance.Light))
        page(1).assertIsDisplayed()
        composeRule.onNodeWithContentDescription(string(R.string.previous)).assertIsNotEnabled()
        // Page 1 is marked: the label reads Delete, and the toggle offers Keep.
        composeRule.onNodeWithText(string(R.string.delete_2)).assertIsDisplayed()
        composeRule.onNodeWithText(string(R.string.keep_2)).assertIsDisplayed()
        composeRule.onNodeWithText(string(R.string.resolution)).assertIsDisplayed()
        composeRule.onNodeWithText(string(R.string.file_size)).assertIsDisplayed()
        next()
        page(2).assertIsDisplayed()
        composeRule.onNodeWithText(string(R.string.best_quality)).assertIsDisplayed()
        composeRule.onNodeWithText(string(R.string.keep_as_best)).assertDoesNotExist()
    }

    @Test
    fun deleteAndKeepToggleTheMark() {
        show(Appearance.Dark)
        composeRule.onNodeWithText(string(R.string.keep_2)).performClick()
        composeRule.runOnIdle { assertFalse(items[0].key in selection) }
        // Kept: the label reads Keep, and the toggle offers Delete again.
        composeRule.onNodeWithText(string(R.string.keep_2)).assertIsDisplayed()
        composeRule.onNodeWithText(string(R.string.delete_2)).performClick()
        composeRule.runOnIdle { assertEquals(true, items[0].key in selection) }
    }

    /** SAFE-06: Keep as Best on a marked item makes it the keeper and unmarks it. */
    @Test
    fun safe06_keepAsBestUnmarksTheNewKeeper() {
        show()
        next()
        next()
        page(3).assertIsDisplayed()
        composeRule.runOnIdle { assertEquals(true, items[2].key in selection) }
        composeRule.onNodeWithText(string(R.string.keep_as_best)).performClick()
        composeRule.runOnIdle {
            assertEquals(items[2].key, group.keeperKey)
            assertFalse(items[2].key in selection)
        }
        composeRule.onNodeWithText(string(R.string.best_quality)).assertIsDisplayed()
    }

    /** SAFE-19: an unknown size reads "Size unknown", as on the grids and the swipe card. */
    @Test
    fun anUnknownSizeReadsSizeUnknown() {
        group = MediaGroup("g", listOf(items[0].copy(sizeBytes = 0)) + items.drop(1), items[1].key)
        show()
        composeRule.onNodeWithText(string(R.string.size_unknown)).performScrollTo().assertIsDisplayed()
    }

    @Test
    fun showsSharpnessAndExposureBars() {
        show(withQuality = true)
        // The bars sit under the photo: scroll the page to them first.
        composeRule.onNodeWithText(string(R.string.sharpness)).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("100%").assertIsDisplayed()
        composeRule.onNodeWithText(string(R.string.exposure)).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("50%").assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "ar")
    fun rendersRightToLeft() {
        assertEquals(LayoutDirection.Rtl, show())
        composeRule.onNodeWithContentDescription(string(R.string.next)).assertIsDisplayed()
    }

    /** SAFE-19: an unknown size reads "Size unknown", as in the grid, never "0 B" or a bare dash. */
    @Test
    fun safe19_unknownSizeReadsSizeUnknown() {
        val unknown = listOf(mediaItem(1, sizeBytes = 0)) + items.drop(1)
        group = MediaGroup("g", unknown, unknown[1].key)
        show()
        composeRule.onNodeWithText(string(R.string.size_unknown)).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("–").assertDoesNotExist()
    }
}
