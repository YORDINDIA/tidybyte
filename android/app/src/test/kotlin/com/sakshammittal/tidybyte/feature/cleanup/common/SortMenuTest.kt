package com.sakshammittal.tidybyte.feature.cleanup.common

import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sakshammittal.tidybyte.R
import com.sakshammittal.tidybyte.core.designsystem.theme.TidyTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** AND-21: the sort and filter menu checks one choice and reports a new one. */
@RunWith(AndroidJUnit4::class)
class SortMenuTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Test
    fun picksAChoiceAndChecksIt() {
        var sort by mutableStateOf(ItemSort.Largest)
        var filter by mutableStateOf(MediaFilter.All)
        composeRule.setContent {
            TidyTheme {
                Column {
                    SortMenu(sort, ItemSort.options(includingVideos = false), { it.label }, { sort = it })
                    SortMenu(filter, MediaFilter.entries, { it.label }, { filter = it }, title = R.string.filter)
                }
            }
        }
        composeRule.onNodeWithText(context.getString(R.string.sort)).performClick()
        composeRule.onNodeWithText(context.getString(R.string.largest)).assertIsSelected()
        composeRule.onNodeWithText(context.getString(R.string.newest)).assertIsNotSelected().performClick()
        composeRule.runOnIdle { assertEquals(ItemSort.Newest, sort) }
        composeRule.onNodeWithText(context.getString(R.string.newest)).assertDoesNotExist()

        composeRule.onNodeWithText(context.getString(R.string.filter)).performClick()
        composeRule.onNodeWithText(context.getString(R.string.videos)).performClick()
        composeRule.runOnIdle { assertEquals(MediaFilter.Videos, filter) }
    }
}
