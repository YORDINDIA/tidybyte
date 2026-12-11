package com.sakshammittal.tidybyte.feature.activity

import android.content.Context
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sakshammittal.tidybyte.R
import com.sakshammittal.tidybyte.core.data.api.CleanupKind
import com.sakshammittal.tidybyte.core.data.api.LedgerEvent
import com.sakshammittal.tidybyte.core.data.api.LedgerSummary
import com.sakshammittal.tidybyte.core.designsystem.theme.Appearance
import com.sakshammittal.tidybyte.core.designsystem.theme.TidyTheme
import java.time.ZoneOffset
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** AND-39 renders: the figures in light, dark, RTL and font scale 2, the cached note, and the empty state. */
@RunWith(AndroidJUnit4::class)
class ActivityRenderTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val now = 1_750_000_000_000L
    private val summary = LedgerSummary.build(
        listOf(
            LedgerEvent(CleanupKind.Screenshots, 2, 500, now),
            LedgerEvent(CleanupKind.Restored, -1, -100, now),
        ),
        now,
        ZoneOffset.UTC,
    )

    private fun show(state: ActivityState, appearance: Appearance = Appearance.System, rtl: Boolean = false, fontScale: Float = 1f) {
        composeRule.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density.density, fontScale),
                LocalLayoutDirection provides if (rtl) LayoutDirection.Rtl else LayoutDirection.Ltr,
            ) {
                TidyTheme(appearance) {
                    ActivityContent(state = state, onBack = {})
                }
            }
        }
    }

    private fun text(id: Int) = context.getString(id)

    @Test
    fun rendersInLight() {
        show(ActivityState(summary), Appearance.Light)
        composeRule.onNodeWithText(text(R.string.activity_hero_detail)).assertIsDisplayed()
    }

    @Test
    fun rendersInDark() {
        show(ActivityState(summary), Appearance.Dark)
        composeRule.onNodeWithText(text(R.string.activity_hero_detail)).assertIsDisplayed()
    }

    @Test
    fun rendersRightToLeft() {
        show(ActivityState(summary), rtl = true)
        composeRule.onNodeWithText(text(R.string.activity_hero_detail)).assertIsDisplayed()
    }

    @Test
    fun rendersAtFontScale2() {
        show(ActivityState(summary), fontScale = 2f)
        composeRule.onNodeWithText(text(R.string.activity_hero_detail)).assertIsDisplayed()
    }

    @Test
    fun staleFiguresSayTheyAreCached() {
        show(ActivityState(summary, stale = true))
        composeRule.onNodeWithText(text(R.string.activity_cached_note)).assertIsDisplayed()
    }

    @Test
    fun noActivityShowsTheEmptyState() {
        show(ActivityState(LedgerSummary.build(emptyList(), now, ZoneOffset.UTC)))
        composeRule.onNodeWithText(text(R.string.activity_empty)).assertIsDisplayed()
    }

    /** Only restores (of trash this app never credited) net to a negative count: still nothing to show. */
    @Test
    fun aNegativeNetCountShowsTheEmptyState() {
        show(ActivityState(LedgerSummary.build(listOf(LedgerEvent(CleanupKind.Restored, -1, -100, now)), now, ZoneOffset.UTC)))
        composeRule.onNodeWithText(text(R.string.activity_empty)).assertIsDisplayed()
    }
}
