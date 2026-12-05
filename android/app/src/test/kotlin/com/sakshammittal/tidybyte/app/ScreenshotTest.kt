package com.sakshammittal.tidybyte.app

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sakshammittal.tidybyte.R
import com.sakshammittal.tidybyte.app.navigation.DeepLink
import com.sakshammittal.tidybyte.app.navigation.Navigator
import com.sakshammittal.tidybyte.app.navigation.SessionGate
import com.sakshammittal.tidybyte.app.navigation.Tab
import com.sakshammittal.tidybyte.app.navigation.rememberNavigator
import com.sakshammittal.tidybyte.core.designsystem.component.DeleteActionBar
import com.sakshammittal.tidybyte.core.designsystem.component.DestructiveConfirmDialog
import com.sakshammittal.tidybyte.core.designsystem.component.MediaGrid
import com.sakshammittal.tidybyte.core.designsystem.component.ScanProgressCard
import com.sakshammittal.tidybyte.core.designsystem.component.ToolScaffold
import com.sakshammittal.tidybyte.core.designsystem.component.ToolState
import com.sakshammittal.tidybyte.core.designsystem.theme.Appearance
import com.sakshammittal.tidybyte.core.designsystem.theme.TidyTheme
import com.sakshammittal.tidybyte.core.media.api.CleanupTool
import com.sakshammittal.tidybyte.fakes.FakeThumbnailLoader
import com.sakshammittal.tidybyte.fakes.mediaItem
import java.io.File
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * PNGs for design review. Runs only when the `TIDY_SCREENSHOTS` environment variable names an output
 * folder, so the normal gate writes no files: `TIDY_SCREENSHOTS=/abs/dir ./gradlew testStandardDebugUnitTest
 * --tests '*.ScreenshotTest' --rerun`. SDK 30 shows the fallback scheme, not a wallpaper scheme.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [30], qualifiers = "w412dp-h915dp-xhdpi")
class ScreenshotTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val outDir: File? = System.getenv("TIDY_SCREENSHOTS")?.let(::File)
    private var appearance by mutableStateOf(Appearance.Light)
    private lateinit var navigator: Navigator

    @Before
    fun requireOutputFolder() {
        assumeTrue("TIDY_SCREENSHOTS not set", outDir != null)
        outDir!!.mkdirs()
    }

    private fun save(name: String, node: SemanticsNodeInteraction = composeRule.onRoot()) {
        composeRule.waitForIdle()
        val bitmap = node.captureToImage().asAndroidBitmap()
        File(outDir, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun setShell() {
        composeRule.setContent {
            androidx.compose.runtime.CompositionLocalProvider(com.sakshammittal.tidybyte.app.LocalAppContainer provides androidx.test.core.app.ApplicationProvider.getApplicationContext<com.sakshammittal.tidybyte.app.TidyApplication>().container) {
                TidyTheme(appearance) { RootScaffold(rememberNavigator(SessionGate()).also { navigator = it }) }
            }
        }
    }

    private fun suffix() = appearance.name.lowercase()

    @Test
    fun shellOnEachTab() {
        setShell()
        for (mode in listOf(Appearance.Light, Appearance.Dark)) {
            composeRule.runOnIdle { appearance = mode }
            Tab.entries.forEach { tab ->
                composeRule.runOnIdle { navigator.select(tab) }
                save("shell_${tab.name.lowercase()}_${suffix()}")
            }
        }
    }

    @Test
    fun cleanupHomeAndTool() {
        setShell()
        for (mode in listOf(Appearance.Light, Appearance.Dark)) {
            composeRule.runOnIdle {
                appearance = mode
                navigator.handle(DeepLink.CleanupHome)
            }
            composeRule.onNode(hasScrollToIndexAction()).performScrollToIndex(15)
            save("cleanup_home_end_${suffix()}")
            composeRule.runOnIdle { navigator.handle(DeepLink.Tool(CleanupTool.VideoCompression)) }
            save("tool_placeholder_${suffix()}")
        }
    }

    @Test
    @Config(qualifiers = "w840dp-h600dp-xhdpi")
    fun shellOnAWideWindowUsesARail() {
        setShell()
        composeRule.runOnIdle { navigator.handle(DeepLink.CleanupHome) }
        save("wide_cleanup_light")
    }

    @Test
    @Config(qualifiers = "ar-w412dp-h915dp-xhdpi")
    fun shellRightToLeft() {
        setShell()
        save("rtl_ar_swipe")
        composeRule.runOnIdle { navigator.handle(DeepLink.CleanupHome) }
        save("rtl_ar_cleanup_home")
        composeRule.runOnIdle { navigator.handle(DeepLink.Tool(CleanupTool.PhotoCompression)) }
        save("rtl_ar_tool")
        composeRule.runOnIdle { navigator.select(Tab.Storage) }
        save("rtl_ar_storage")
    }

    @Test
    fun toolResultsWithDeleteBarAndDialog() {
        val colors = intArrayOf(0xFF6B8E9F.toInt(), 0xFFB98B5E.toInt(), 0xFF5E7D5A.toInt(), 0xFF8A6F8E.toInt(), 0xFFC9C2B0.toInt(), 0xFF3F4F63.toInt())
        val items = (1L..14L).map { mediaItem(it, isFavorite = it == 2L || it == 7L, mimeType = if (it == 4L) "video/mp4" else "image/jpeg") }
        val loader = FakeThumbnailLoader(thumbnail = { item ->
            Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888).apply { Canvas(this).drawColor(colors[(item.id % colors.size).toInt()]) }
                .asImageBitmap()
        })
        var dialog by mutableStateOf(false)
        composeRule.setContent {
            TidyTheme(appearance) {
                ToolScaffold(
                    title = "Duplicates",
                    state = ToolState.Results,
                    onBack = {},
                    bottomBar = { DeleteActionBar(count = 3, bytes = 14_800_000, onDelete = { dialog = true }) },
                    results = {
                        Column(Modifier.fillMaxSize()) {
                            ScanProgressCard(done = 412, total = 1_280, onCancel = {}, modifier = Modifier.padding(16.dp))
                            MediaGrid(items, loader, selectedKeys = items.take(3).map { it.key }.toSet(), onToggle = {})
                        }
                    },
                )
                if (dialog) DestructiveConfirmDialog(3, onConfirm = {}, onDismiss = {})
            }
        }
        for (mode in listOf(Appearance.Light, Appearance.Dark)) {
            composeRule.runOnIdle {
                appearance = mode
                dialog = false
            }
            save("tool_results_${suffix()}")
            composeRule.runOnIdle { dialog = true }
            save("dialog_${suffix()}", composeRule.onNode(isDialog()))
        }
    }

    @Test
    fun deleteBarDisabled() {
        composeRule.setContent {
            TidyTheme(appearance) {
                Surface { Column { DeleteActionBar(count = 0, bytes = null, onDelete = {}) } }
            }
        }
        save("delete_bar_disabled_light")
        composeRule.runOnIdle { appearance = Appearance.Dark }
        save("delete_bar_disabled_dark")
    }

    @Test
    fun tabSwipeIconLarge() {
        composeRule.setContent {
            TidyTheme(appearance) {
                Surface {
                    Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(painterResource(R.drawable.ic_tab_swipe), null, Modifier.size(192.dp))
                        // The four tab icons side by side at 2x, to compare weight and optical size.
                        Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                            listOf(R.drawable.ic_tab_swipe, R.drawable.ic_auto_awesome, R.drawable.ic_pie_chart, R.drawable.ic_settings).forEach {
                                Icon(painterResource(it), null, Modifier.size(48.dp), tint = MaterialTheme.colorScheme.onSurface)
                            }
                        }
                    }
                }
            }
        }
        save("ic_tab_swipe_large")
    }
}
