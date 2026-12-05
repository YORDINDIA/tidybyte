package com.sakshammittal.tidybyte.core.designsystem.component

import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.LayoutDirection
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sakshammittal.tidybyte.R
import com.sakshammittal.tidybyte.core.designsystem.theme.Appearance
import com.sakshammittal.tidybyte.core.designsystem.theme.TidyTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** AND-06: the partial-access and "moves waiting" banners render in light, dark and RTL, and every action works. */
@RunWith(AndroidJUnit4::class)
class AccessBannersTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val taps = mutableListOf<String>()

    private fun show(appearance: Appearance = Appearance.System, queued: Int = 3, failed: Int = 0): LayoutDirection {
        lateinit var direction: LayoutDirection
        composeRule.setContent {
            TidyTheme(appearance) {
                direction = LocalLayoutDirection.current
                Column {
                    LimitedAccessBanner(onSelectMore = { taps += "more" }, firstTime = true)
                    MovesWaitingBanner(queued, failed, { taps += "move" }, { taps += "discard" }, { taps += "retry" })
                }
            }
        }
        return direction
    }

    private fun text(id: Int) = composeRule.onNodeWithText(context.getString(id))
    private fun plural(id: Int, n: Int) = composeRule.onNodeWithText(context.resources.getQuantityString(id, n, n))

    private fun rendersBoth() {
        text(R.string.limited_photo_access).assertIsDisplayed()
        text(R.string.you_shared_some_photos_with_tidybyte_to_clean_up_your_whole).assertIsDisplayed()
        plural(R.plurals.access_n_moves_waiting, 3).assertIsDisplayed()
    }

    @Test
    fun rendersInLight() {
        assertEquals(LayoutDirection.Ltr, show(Appearance.Light))
        rendersBoth()
    }

    @Test
    fun rendersInDark() {
        assertEquals(LayoutDirection.Ltr, show(Appearance.Dark))
        rendersBoth()
    }

    @Test
    @Config(qualifiers = "ar")
    fun rendersRightToLeft() {
        assertEquals(LayoutDirection.Rtl, show())
        text(R.string.limited_photo_access).assertIsDisplayed()
        text(R.string.access_move_now).assertIsDisplayed()
    }

    @Test
    fun everyActionCallsItsHandler() {
        show()
        text(R.string.add_more_photos).performClick()
        text(R.string.access_move_now).performClick()
        text(R.string.discard).performClick()
        composeRule.runOnIdle { assertEquals(listOf("more", "move", "discard"), taps) }
    }

    @Test
    fun aFailedMoveOffersTryAgainInPlaceOfMoveNow() {
        show(queued = 0, failed = 2)
        plural(R.plurals.access_couldn_t_move_n_items, 2).assertIsDisplayed()
        text(R.string.access_move_now).assertDoesNotExist()
        text(R.string.discard).assertDoesNotExist()
        text(R.string.try_again).performClick()
        composeRule.runOnIdle { assertEquals(listOf("retry"), taps) }
    }

    @Test
    fun nothingWaitingShowsNoBanner() {
        var queued by mutableStateOf(1)
        composeRule.setContent { TidyTheme { MovesWaitingBanner(queued, 0, {}, {}, {}) } }
        plural(R.plurals.access_n_moves_waiting, 1).assertIsDisplayed()
        composeRule.runOnIdle { queued = 0 }
        text(R.string.access_move_now).assertDoesNotExist()
    }
}
