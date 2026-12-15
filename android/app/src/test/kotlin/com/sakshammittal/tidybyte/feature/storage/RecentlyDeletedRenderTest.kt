package com.sakshammittal.tidybyte.feature.storage

import android.content.Context
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sakshammittal.tidybyte.R
import com.sakshammittal.tidybyte.core.designsystem.component.LocalMediaChangesEnabled
import com.sakshammittal.tidybyte.core.designsystem.theme.Appearance
import com.sakshammittal.tidybyte.core.designsystem.theme.TidyTheme
import com.sakshammittal.tidybyte.core.media.api.MediaItem
import com.sakshammittal.tidybyte.core.media.api.ThumbnailLoader
import com.sakshammittal.tidybyte.fakes.mediaItem
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** AND-50 renders: the list in light, dark, RTL and font scale 2, the empty state, and the selection controls. */
@RunWith(AndroidJUnit4::class)
class RecentlyDeletedRenderTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val one = mediaItem(1, "IMG_1.jpg", sizeBytes = 4_000_000)
    private val two = mediaItem(2, "VID_2.mp4", "Movies/", "video/mp4", 80_000_000)
    private val loaded = RecentlyDeletedState(
        rows = listOf(TrashRow(one, 1_900_000_000L, 3), TrashRow(two, null, null)),
        loaded = true,
    )
    private val thumbnails = object : ThumbnailLoader {
        override suspend fun load(item: MediaItem, sizePx: Int) = null
        override suspend fun decodeForAnalysis(item: MediaItem, maxEdgePx: Int) = null
        override fun evict(keys: Collection<String>) {}
        override fun clear() {}
    }
    private val toggled = mutableListOf<String>()
    private var restores = 0
    private var retries = 0

    private fun show(
        state: RecentlyDeletedState = loaded,
        appearance: Appearance = Appearance.System,
        rtl: Boolean = false,
        fontScale: Float = 1f,
        canChangeMedia: Boolean = true,
    ) {
        composeRule.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(
                LocalMediaChangesEnabled provides canChangeMedia,
                LocalDensity provides Density(density.density, fontScale),
                LocalLayoutDirection provides if (rtl) LayoutDirection.Rtl else LayoutDirection.Ltr,
            ) {
                TidyTheme(appearance) {
                    RecentlyDeletedContent(
                        state = state,
                        thumbnails = thumbnails,
                        onToggle = { toggled += it },
                        onSelectAll = {},
                        onClearSelection = {},
                        onRestore = { restores++ },
                        onRetry = { retries++ },
                        onBack = {},
                    )
                }
            }
        }
    }

    private fun text(id: Int) = context.getString(id)

    @Test
    fun rendersInLight() {
        show(appearance = Appearance.Light)
        composeRule.onNodeWithText(text(R.string.storage_recently_deleted_note)).assertIsDisplayed()
    }

    @Test
    fun rendersInDark() {
        show(appearance = Appearance.Dark)
        composeRule.onNodeWithText(text(R.string.storage_recently_deleted_note)).assertIsDisplayed()
    }

    @Test
    fun rendersRightToLeft() {
        show(rtl = true)
        composeRule.onNodeWithText(text(R.string.storage_recently_deleted_note)).assertIsDisplayed()
    }

    @Test
    fun rendersAtFontScale2() {
        show(fontScale = 2f)
        composeRule.onNodeWithText(text(R.string.storage_recently_deleted_note)).assertIsDisplayed()
    }

    @Test
    fun showsExpiryPerRow() {
        show()
        composeRule.onNodeWithText(context.resources.getQuantityString(R.plurals.storage_trash_expires_in, 3, 3)).assertIsDisplayed()
        composeRule.onNodeWithText(text(R.string.storage_trash_expiry_unknown)).assertIsDisplayed()
    }

    /** SAFE-04: no permanent delete control is drawn: no "Delete now", "Delete forever" or "Empty trash". */
    @Test
    fun drawsNoDeleteControlSAFE04() {
        show()
        listOf("Delete now", "Delete forever", "Empty trash").forEach { label ->
            composeRule.onAllNodesWithText(label).assertCountEquals(0)
        }
    }

    @Test
    fun tappingACellSelectsIt() {
        show()
        composeRule.onNodeWithText(text(R.string.cleanup_restore)).assertIsNotEnabled()
        composeRule.onAllNodes(isToggleable())[0].performClick()
        assertEquals(listOf(one.key), toggled)
    }

    @Test
    fun readOnlyModeShowsTheTrashButDisablesRestoreEvenWithASelection() {
        show(state = loaded.copy(selected = setOf(one.key)), canChangeMedia = false)
        composeRule.onNodeWithText(text(R.string.storage_recently_deleted_note)).assertIsDisplayed()
        composeRule.onNodeWithText(text(R.string.cleanup_restore)).assertIsNotEnabled()
        assertEquals(0, restores)
    }

    @Test
    fun restoreIsEnabledWithASelectionAndRestores() {
        show(state = loaded.copy(selected = setOf(one.key)))
        composeRule.onNodeWithText(text(R.string.cleanup_restore)).assertIsEnabled().performClick()
        assertEquals(1, restores)
    }

    /** SAFE-19: an unknown size says so in the header and under its cell. */
    @Test
    fun anUnknownSizeSaysSizeUnknownSAFE19() {
        val unknown = mediaItem(3, "IMG_3.jpg", sizeBytes = 0)
        show(state = loaded.copy(rows = loaded.rows + TrashRow(unknown, null, null)))
        val label = context.getString(R.string.storage_size_unknown)
        composeRule.onNodeWithText(context.resources.getQuantityString(R.plurals.storage_trash_detail, 3, 3, label)).assertIsDisplayed()
        composeRule.onNodeWithText(label).assertExists()
    }

    @Test
    fun failedReadOffersRetryInsteadOfAnEmptyTrashOrRestore() {
        show(state = loaded.copy(loaded = false, readFailed = true, selected = setOf(one.key)))
        composeRule.onNodeWithText(text(R.string.storage_trash_empty)).assertDoesNotExist()
        composeRule.onNodeWithText(text(R.string.cleanup_restore)).assertDoesNotExist()
        composeRule.onNodeWithText(text(R.string.try_again)).assertIsDisplayed().performClick()
        assertEquals(1, retries)
        assertEquals(0, restores)
    }

    @Test
    fun emptyTrashSaysSo() {
        show(state = RecentlyDeletedState(loaded = true))
        composeRule.onNodeWithText(text(R.string.storage_trash_empty)).assertIsDisplayed()
    }
}
