package com.sakshammittal.tidybyte.core.designsystem.component

import android.graphics.Bitmap
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sakshammittal.tidybyte.R
import com.sakshammittal.tidybyte.core.designsystem.theme.Appearance
import com.sakshammittal.tidybyte.core.designsystem.theme.TidyTheme
import com.sakshammittal.tidybyte.fakes.FakeThumbnailLoader
import com.sakshammittal.tidybyte.fakes.mediaItem
import androidx.compose.ui.graphics.ImageBitmap
import com.sakshammittal.tidybyte.core.media.api.MediaItem
import com.sakshammittal.tidybyte.core.media.api.ThumbnailLoader
import kotlinx.coroutines.awaitCancellation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
class ComponentsRenderTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val items = (1L..6L).map { mediaItem(it, isFavorite = it == 2L, mimeType = if (it == 3L) "video/mp4" else "image/jpeg") }
    private val loader = FakeThumbnailLoader(thumbnail = { Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888).asImageBitmap() })
    private val context = ApplicationProvider.getApplicationContext<android.content.Context>()

    private val cases: List<Pair<String, @Composable () -> Unit>> = listOf(
        "MediaThumbnail" to { MediaThumbnail(items[0], loader, Modifier.size(96.dp).testTag(TAG)) },
        "MediaGrid" to { MediaGrid(items, loader, setOf(items[0].key), {}, Modifier.fillMaxSize().testTag(TAG)) },
        "ToolScaffold" to {
            ToolScaffold("Duplicates", ToolState.Results, onBack = {}, modifier = Modifier.testTag(TAG), results = { Text("results") })
        },
        "EmptyState" to { EmptyState(R.drawable.ic_check_circle, "Title", "Body", Modifier.testTag(TAG)) },
        "ScanProgressCard" to { ScanProgressCard(3, 10, {}, Modifier.testTag(TAG)) },
        "DeleteActionBar" to { DeleteActionBar(12, 48_000_000, {}, Modifier.testTag(TAG)) },
        "TidySnackbarHost" to {
            val host = remember { SnackbarHostState() }
            LaunchedEffect(host) { host.showSnackbar("Snackbar", duration = SnackbarDuration.Indefinite) }
            Box(Modifier.fillMaxSize()) { TidySnackbarHost(host, Modifier.testTag(TAG)) }
        },
        "DestructiveConfirmDialog" to { DestructiveConfirmDialog(3, {}, {}) },
    )

    /** Shows each case in turn in one composition and checks that it lays out on screen. */
    private fun renderEach(appearance: Appearance): LayoutDirection {
        var index by mutableIntStateOf(0)
        lateinit var direction: LayoutDirection
        composeRule.setContent {
            TidyTheme(appearance) {
                direction = LocalLayoutDirection.current
                cases[index].second()
            }
        }
        cases.forEachIndexed { i, (name, _) ->
            composeRule.runOnIdle { index = i }
            composeRule.waitForIdle()
            val node = if (name == "DestructiveConfirmDialog") composeRule.onNode(isDialog()) else composeRule.onNodeWithTag(TAG)
            try {
                node.assertIsDisplayed()
            } catch (e: AssertionError) {
                throw AssertionError("$name did not render in $appearance", e)
            }
        }
        return direction
    }

    @Test
    fun rendersInLight() {
        assertEquals(LayoutDirection.Ltr, renderEach(Appearance.Light))
    }

    @Test
    fun rendersInDark() {
        assertEquals(LayoutDirection.Ltr, renderEach(Appearance.Dark))
    }

    @Test
    @Config(qualifiers = "ar")
    fun rendersInArabicRightToLeft() {
        assertEquals(LayoutDirection.Rtl, renderEach(Appearance.System))
    }

    @Test
    fun deleteActionBarIsDisabledAtZero() {
        var count by mutableIntStateOf(0)
        composeRule.setContent { TidyTheme { DeleteActionBar(count, null, {}) } }
        composeRule.onNode(hasClickAction()).assertIsNotEnabled()
        composeRule.runOnIdle { count = 2 }
        composeRule.onNode(hasClickAction()).assertIsEnabled()
        composeRule.onNodeWithText(context.resources.getQuantityString(R.plurals.delete_n, 2, 2)).assertIsDisplayed()
    }

    @Test
    fun deleteActionBarNamesCountAndSize() {
        composeRule.setContent { TidyTheme { DeleteActionBar(12, 48_000_000, {}) } }
        val label = composeRule.onAllNodesWithText("Delete 12 · ", substring = true).fetchSemanticsNodes()
        assertEquals(1, label.size)
    }

    @Test
    fun mediaGridTogglesSelection() {
        composeRule.setContent {
            var selected by remember { mutableStateOf(emptySet<String>()) }
            TidyTheme {
                MediaGrid(items, loader, selected, onToggle = { item ->
                    selected = if (item.key in selected) selected - item.key else selected + item.key
                })
            }
        }
        val cells = composeRule.onAllNodes(isToggleable())
        assertEquals(items.size, cells.fetchSemanticsNodes().size)
        cells[0].assertIsOff()
        cells[0].performClick()
        cells[0].assertIsOn()
        cells[1].assertIsOff()
        cells[0].performClick()
        cells[0].assertIsOff()
        assertTrue(loader.loaded.isNotEmpty())
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun thumbnailDropsThePreviousItemsBitmapWhileTheNextLoads() {
        val red = android.graphics.Color.RED
        // Item 1 loads at once; any other item never finishes loading.
        val slowLoader = object : ThumbnailLoader by FakeThumbnailLoader() {
            override suspend fun load(item: MediaItem, sizePx: Int): ImageBitmap? =
                if (item.id == 1L) Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888).apply { eraseColor(red) }.asImageBitmap() else awaitCancellation()
        }
        var item by mutableStateOf(items[0])
        composeRule.setContent { TidyTheme { MediaThumbnail(item, slowLoader, Modifier.size(48.dp).testTag(TAG)) } }
        fun centerPixel() = composeRule.onNodeWithTag(TAG).captureToImage().asAndroidBitmap().let { it.getPixel(it.width / 2, it.height / 2) }

        assertEquals(red, centerPixel())
        composeRule.runOnIdle { item = items[1] }
        composeRule.waitForIdle()
        assertTrue("item 2 is loading but item 1 still shows", centerPixel() != red)
    }

    private companion object {
        const val TAG = "component"
    }
}
