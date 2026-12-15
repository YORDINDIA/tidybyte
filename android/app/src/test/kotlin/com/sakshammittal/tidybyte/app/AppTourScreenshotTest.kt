package com.sakshammittal.tidybyte.app

import android.Manifest
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.net.Uri
import android.os.Process
import android.os.storage.StorageManager
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import com.sakshammittal.tidybyte.R
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sakshammittal.tidybyte.core.data.prefs.PrefKeys
import com.sakshammittal.tidybyte.core.media.api.CleanupTool
import com.sakshammittal.tidybyte.core.media.api.MediaItem
import com.sakshammittal.tidybyte.fakes.FakeMediaStore
import com.sakshammittal.tidybyte.fakes.FakeThumbnailLoader
import com.sakshammittal.tidybyte.fakes.mediaItem
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.StorageVolumeBuilder
import org.robolectric.annotation.GraphicsMode

/**
 * A screenshot of every screen of the real app: `MainActivity` over a fake MediaStore that holds a small,
 * varied library. Runs only when `TIDY_TOUR` names an output folder, so the gate writes no files:
 * `TIDY_TOUR=/abs/dir ./gradlew testStandardDebugUnitTest --tests '*.AppTourScreenshotTest' --rerun`.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w412dp-h915dp-xhdpi")
class AppTourScreenshotTest {
    @get:Rule
    val composeRule = createEmptyComposeRule()

    private val outDir: File? = System.getenv("TIDY_TOUR")?.let(::File)
    private val app get() = ApplicationProvider.getApplicationContext<TidyApplication>()
    private lateinit var store: FakeMediaStore
    private var scenario: ActivityScenario<MainActivity>? = null

    @Before
    fun seed() {
        assumeTrue("TIDY_TOUR not set", outDir != null)
        outDir!!.mkdirs()
        shadowOf(app).grantPermissions(
            Manifest.permission.READ_MEDIA_IMAGES,
            Manifest.permission.READ_MEDIA_VIDEO,
            Manifest.permission.ACCESS_MEDIA_LOCATION,
            Manifest.permission.POST_NOTIFICATIONS,
        )
        // MediaStore.getExternalVolumeNames reads the mounted volumes; Robolectric has none by default.
        shadowOf(app.getSystemService(StorageManager::class.java)).addStorageVolume(
            StorageVolumeBuilder("primary", app.filesDir, "Internal", Process.myUserHandle(), "mounted")
                .setIsPrimary(true).setIsEmulated(true).build(),
        )
        store = FakeMediaStore.install()
        val day = 86_400_000L
        val now = System.currentTimeMillis()
        val palette = listOf(
            0xFF6B8E9F to 0xFFD8C3A5, 0xFFB98B5E to 0xFF3F4F63, 0xFF5E7D5A to 0xFFE6D3A3,
            0xFF8A6F8E to 0xFFF2C6B4, 0xFF2E4057 to 0xFF99B898, 0xFFE07A5F to 0xFF3D405B,
        )
        var id = 1L
        val colors = mutableMapOf<String, Pair<Int, Int>>()
        fun add(name: String, path: String, mime: String = "image/jpeg", size: Long = 2_400_000, ageDays: Int, favorite: Boolean = false) {
            val item = mediaItem(id, displayName = name, relativePath = path, mimeType = mime, sizeBytes = size,
                dateTakenMs = now - ageDays * day, dateModifiedMs = now - ageDays * day, isFavorite = favorite)
            store.add(item)
            val (a, b) = palette[(id % palette.size).toInt()]
            colors[item.key] = a.toInt() to b.toInt()
            id++
        }
        repeat(24) { add("IMG_2026${1000 + it}.jpg", "DCIM/Camera/", ageDays = it * 9, favorite = it == 3) }
        repeat(4) { add("IMG_20261120_1010${it}_BURST00$it.jpg", "DCIM/Camera/", ageDays = 20) }
        repeat(6) { add("Screenshot_2026110$it.png", "Pictures/Screenshots/", mime = "image/png", size = 600_000, ageDays = 30 + it) }
        repeat(3) { add("screen-2026110$it.mp4", "Movies/Screen recordings/", mime = "video/mp4", size = 180_000_000, ageDays = 40 + it) }
        repeat(5) { add("IMG-2026-WA00$it.jpg", "Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Images/", size = 300_000, ageDays = 50 + it) }
        repeat(3) { add("VID_2026${2000 + it}.mp4", "DCIM/Camera/", mime = "video/mp4", size = 900_000_000L + it * 100_000_000L, ageDays = 60 + it) }
        repeat(4) { add("Trip_$it.jpg", "Pictures/Trip to Lisbon/", ageDays = 120 + it) }
        runBlocking { app.container.preferences.set(PrefKeys.hasCompletedOnboarding, true) }
        // Robolectric's native image decoder aborts the test JVM, so thumbnails are drawn, not decoded. The container
        // builds its loader on first use; swap the lazy value before anything reads it.
        val gradient = { item: MediaItem ->
            val (a, b) = colors[item.key] ?: (0xFF888888.toInt() to 0xFFCCCCCC.toInt())
            Bitmap.createBitmap(320, 240, Bitmap.Config.ARGB_8888).apply {
                Canvas(this).drawRect(0f, 0f, 320f, 240f, Paint().apply {
                    shader = LinearGradient(0f, 0f, 320f, 240f, a, b, Shader.TileMode.CLAMP)
                })
            }
        }
        AppContainer::class.java.getDeclaredField("thumbnails\$delegate").apply { isAccessible = true }
            .set(app.container, lazyOf(FakeThumbnailLoader(thumbnail = { gradient(it).asImageBitmap() }, analysisBitmap = gradient)))
    }

    @After
    fun close() {
        scenario?.close()
    }

    private fun launch(link: String? = null) {
        scenario?.close()
        val intent = Intent(app, MainActivity::class.java).apply { link?.let { data = Uri.parse(it) } }
        scenario = ActivityScenario.launch(intent)
        settle()
    }

    private fun settle() {
        repeat(6) {
            shadowOf(android.os.Looper.getMainLooper()).idle()
            composeRule.waitForIdle()
            Thread.sleep(150)
        }
    }

    private fun save(name: String) {
        settle()
        val dialogs = composeRule.onAllNodes(isDialog())
        val node = if (dialogs.fetchSemanticsNodes().isEmpty()) composeRule.onRoot() else dialogs.onFirst()
        val bitmap = node.captureToImage().asAndroidBitmap()
        File(outDir, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun text(res: Int) = app.getString(res)

    /** Taps the first node with [label], scrolling to it first where it scrolls. False if there is none. */
    private fun tap(label: String, substring: Boolean = false): Boolean {
        val nodes = composeRule.onAllNodesWithText(label, substring = substring, ignoreCase = true)
        if (nodes.fetchSemanticsNodes().isEmpty()) {
            // A lazy list composes only what is on screen: scroll it to the label first.
            runCatching {
                composeRule.onAllNodes(hasScrollToNodeAction()).onFirst()
                    .performScrollToNode(hasText(label, substring = substring, ignoreCase = true))
            }
            settle()
        }
        if (nodes.fetchSemanticsNodes().isEmpty()) {
            println("TOUR: no node '$label'")
            return false
        }
        val node = nodes.onFirst()
        runCatching { node.performScrollTo() }
        node.performClick()
        settle()
        return true
    }

    private fun tapDescription(label: String): Boolean {
        val nodes = composeRule.onAllNodesWithContentDescription(label, substring = true, ignoreCase = true)
        if (nodes.fetchSemanticsNodes().isEmpty()) {
            println("TOUR: no description '$label'")
            return false
        }
        nodes.onFirst().performClick()
        settle()
        return true
    }

    private fun waitScan() {
        repeat(20) { settle() }
    }

    @Test
    fun everyScreen() {
        launch("tidybyte://swipe")
        save("01_swipe_home")
        launch("tidybyte://cleanup")
        save("02_cleanup_home")
        launch("tidybyte://storage")
        save("03_storage")
        launch("tidybyte://activity")
        save("04_activity")
        launch("tidybyte://storage")
        if (tap(text(R.string.platform_recently_deleted))) save("05_recently_deleted")
        launch("tidybyte://swipe")
        tap(text(R.string.settings))
        save("06_settings")
        if (tap(text(R.string.settings_open_source_licenses))) save("07_licenses")
        launch("tidybyte://swipe")
        tap(text(R.string.settings))
        if (tap(text(R.string.swipe_guide))) save("08_swipe_guide")
        CleanupTool.entries.forEachIndexed { i, tool ->
            launch("tidybyte://cleanup/${tool.key}")
            save("1${"%02d".format(i)}_tool_${tool.key}")
            if (tap(text(R.string.start_scan))) {
                waitScan()
                save("1${"%02d".format(i)}_tool_${tool.key}_scanned")
            }
        }
        launch("tidybyte://cleanup/screenshots")
        tap(text(R.string.select_all))
        save("200_screenshots_selected")
        if (tap(text(R.string.delete_2), substring = true)) save("201_screenshots_confirm")
        launch("tidybyte://cleanup/videoCompression")
        if (tapDescription(text(R.string.compression_history)) || tapDescription(text(R.string.history))) save("202_compression_history")
    }

    @Test
    fun swipeSession() {
        launch("tidybyte://swipe")
        tap(text(R.string.start_with_x).substringBefore("%").trim(), substring = true)
        repeat(4) { settle() }
        save("300_session_first_card")
        if (tapDescription(text(R.string.delete_2))) save("301_session_after_delete")
        if (tapDescription(text(R.string.keep_2))) save("302_session_after_keep")
        composeRule.onRoot().performTouchInput { swipeLeft() }
        settle()
        save("303_session_after_swipe")
        scenario?.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        settle()
        save("304_session_exit")
    }

    /** A tall window shows each long page whole, to judge its density. */
    @Test
    @Config(qualifiers = "w412dp-h2200dp-xhdpi")
    fun longPages() {
        launch("tidybyte://swipe")
        save("400_long_swipe_home")
        launch("tidybyte://cleanup")
        save("401_long_cleanup_home")
        launch("tidybyte://storage")
        save("402_long_storage")
        launch("tidybyte://swipe")
        tap(text(R.string.settings))
        save("403_long_settings")
    }

    @Test
    @Config(qualifiers = "w412dp-h915dp-night-xhdpi")
    fun darkTabs() {
        launch("tidybyte://swipe")
        save("500_dark_swipe_home")
        launch("tidybyte://cleanup")
        save("501_dark_cleanup_home")
        launch("tidybyte://storage")
        save("502_dark_storage")
        launch("tidybyte://cleanup/largeFiles")
        save("503_dark_large_files")
    }

    @Test
    fun onboarding() {
        runBlocking { app.container.preferences.set(PrefKeys.hasCompletedOnboarding, false) }
        launch()
        save("600_onboarding_1")
        if (tap(text(R.string.s_continue))) save("601_onboarding_2")
        if (tap(text(R.string.s_continue))) save("602_onboarding_3")
    }
}
