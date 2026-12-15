package com.sakshammittal.tidybyte.app

import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sakshammittal.tidybyte.R
import com.sakshammittal.tidybyte.core.designsystem.component.LocalMediaChangesEnabled
import com.sakshammittal.tidybyte.core.designsystem.component.MovesWaitingBanner
import com.sakshammittal.tidybyte.core.designsystem.theme.TidyTheme
import com.sakshammittal.tidybyte.fakes.mediaItem
import com.sakshammittal.tidybyte.feature.cleanup.common.CompressionBar
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w412dp-h915dp")
class ReadOnlyUiTest {
    @get:Rule
    val compose = createComposeRule()

    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Test
    @Config(qualifiers = "w320dp-h480dp", fontScale = 2f)
    fun retryAfterDatabaseFailureIsReachableAtLargeTextSizes() {
        var attempts = 0
        compose.setContent { TidyTheme { DatabaseErrorScreen { attempts++ } } }
        compose.onNodeWithText(context.getString(R.string.try_again)).performScrollTo().assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(1, attempts) }
    }

    @Test
    fun readOnlyWarningIsVisibleWithTheTabShell() {
        val container = (context as TidyApplication).container
        compose.setContent {
            CompositionLocalProvider(LocalAppContainer provides container, LocalMediaChangesEnabled provides false) {
                TidyApp()
            }
        }
        compose.onNodeWithText(context.getString(R.string.app_database_memory_warning)).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.settings)).assertIsDisplayed().performClick()
        compose.onNodeWithText(context.getString(R.string.app_database_memory_warning)).assertIsDisplayed()
    }

    @Test
    fun moveRetryAndCompressionAreDisabledWithoutDurableHistory() {
        compose.setContent {
            TidyTheme {
                CompositionLocalProvider(LocalMediaChangesEnabled provides false) {
                    Column {
                        MovesWaitingBanner(1, 0, {}, {}, {})
                        MovesWaitingBanner(0, 1, {}, {}, {})
                        CompressionBar(listOf(mediaItem(1)), null, {}, {}) {}
                    }
                }
            }
        }
        listOf(R.string.access_move_now, R.string.try_again, R.string.compress).forEach {
            compose.onNodeWithText(context.getString(it)).assertIsNotEnabled()
        }
    }
}
