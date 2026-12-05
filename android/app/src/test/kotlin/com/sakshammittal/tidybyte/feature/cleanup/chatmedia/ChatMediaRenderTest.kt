package com.sakshammittal.tidybyte.feature.cleanup.chatmedia

import android.graphics.Bitmap
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sakshammittal.tidybyte.R
import com.sakshammittal.tidybyte.core.data.prefs.PrefKeys
import com.sakshammittal.tidybyte.core.designsystem.theme.Appearance
import com.sakshammittal.tidybyte.core.designsystem.theme.TidyTheme
import com.sakshammittal.tidybyte.core.media.api.MediaQuery
import com.sakshammittal.tidybyte.core.media.api.MediaRepository
import com.sakshammittal.tidybyte.core.media.delete.CleanupDeleteFlow
import com.sakshammittal.tidybyte.core.platform.Formatters
import com.sakshammittal.tidybyte.fakes.FakeAccessRepository
import com.sakshammittal.tidybyte.fakes.FakeCleanupLedger
import com.sakshammittal.tidybyte.fakes.FakeMediaMutations
import com.sakshammittal.tidybyte.fakes.FakeMediaRepository
import com.sakshammittal.tidybyte.fakes.FakeScanRepository
import com.sakshammittal.tidybyte.fakes.FakeThumbnailLoader
import com.sakshammittal.tidybyte.fakes.mediaItem
import com.sakshammittal.tidybyte.fakes.testPreferences
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * AND-32 on screen: Chat Media's error, results with the notice and the bucket chips, a bucket, the media filter, the
 * Albums dialog, No Matching Media and partial access, in light, dark, Arabic and 200 % font, with a click on each
 * control. With `TIDY_SCREENSHOTS=/abs/dir` it also writes PNGs for a visual check.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [30], qualifiers = "w412dp-h915dp-xhdpi")
class ChatMediaRenderTest {
    @get:Rule
    val composeRule = createComposeRule()

    @get:Rule
    val tmp = TemporaryFolder()

    private val outDir: File? = System.getenv("TIDY_SCREENSHOTS")?.let(::File)?.also { it.mkdirs() }
    private val context = ApplicationProvider.getApplicationContext<android.content.Context>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val prefsScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val preferences by lazy { testPreferences(tmp.root, prefsScope) }
    private val scans = FakeScanRepository(scope)
    private val access = FakeAccessRepository()

    private val whatsapp = "Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Images/"

    /** 1-3 WhatsApp Images, 4 a WhatsApp video, 5 Telegram Images, 6 a camera photo. */
    private val fake = FakeMediaRepository(
        listOf(
            mediaItem(1, relativePath = whatsapp),
            mediaItem(2, relativePath = whatsapp),
            mediaItem(3, relativePath = "${whatsapp}Sent/"),
            mediaItem(4, displayName = "VID-4.mp4", relativePath = "Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Video/", mimeType = "video/mp4"),
            mediaItem(5, relativePath = "Telegram/Telegram Images/"),
            mediaItem(6),
        ),
    )
    private var fail = false
    private val media = object : MediaRepository by fake {
        override suspend fun query(query: MediaQuery) = if (fail) throw IOException("Disk read failed") else fake.query(query)
    }
    private val flow = CleanupDeleteFlow(media, access, FakeMediaMutations(), FakeCleanupLedger())
    private val colors = listOf(0xFF6B8E5A, 0xFF3E6B8A, 0xFFB07A4F).map { it.toInt() }
    private val thumbnails = FakeThumbnailLoader(thumbnail = { item ->
        Bitmap.createBitmap(40, 30, Bitmap.Config.ARGB_8888).apply { eraseColor(colors[(item.id % 3).toInt()]) }.asImageBitmap()
    })

    @After
    fun tearDown() {
        scope.cancel()
        prefsScope.cancel()
    }

    private fun string(id: Int) = context.getString(id)
    private fun text(id: Int) = composeRule.onNodeWithText(string(id))
    private fun chip(label: String, count: Int) = context.getString(R.string.x_n, label, count)
    private fun waitFor(value: String) = composeRule.waitUntil(5_000) { composeRule.onAllNodes(hasText(value, substring = true)).fetchSemanticsNodes().isNotEmpty() }
    /** A row of the Albums dialog, scrolled into view: the screen behind it has chips with the same text. */
    private fun row(label: String): SemanticsNodeInteraction {
        composeRule.onNode(hasScrollAction() and hasAnyAncestor(isDialog())).performScrollToNode(hasText(label))
        return composeRule.onNode(hasText(label) and hasAnyAncestor(isDialog()))
    }

    private fun deleteBar(count: Int) =
        context.resources.getQuantityString(R.plurals.designsystem_delete_n_size, count, count, Formatters.fileSize(context, count * 1_000_000L))

    private fun save(name: String, node: SemanticsNodeInteraction = composeRule.onRoot()) {
        val dir = outDir ?: return
        composeRule.waitForIdle()
        val bitmap = node.captureToImage().asAndroidBitmap()
        File(dir, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun assertInside(name: String, vararg labels: String) {
        val root = composeRule.onRoot().fetchSemanticsNode().boundsInRoot
        labels.forEach { label ->
            composeRule.onAllNodes(hasText(label, substring = true)).fetchSemanticsNodes().forEach {
                assertTrue("$name '$label' ${it.boundsInRoot} inside $root", it.boundsInRoot.left >= 0f && it.boundsInRoot.right <= root.right)
            }
        }
    }

    private fun render(name: String, appearance: Appearance) {
        fail = true
        val vm = ChatMediaViewModel(SavedStateHandle(), media, flow, scope, scans, preferences)
        var partial by mutableStateOf(false)
        composeRule.setContent { TidyTheme(appearance) { ChatMediaScreen(vm, thumbnails, onBack = {}, partialAccess = partial) } }

        // A failed query, then Try Again.
        waitFor(string(R.string.something_went_wrong))
        composeRule.onNodeWithText("Disk read failed").assertIsDisplayed()
        save("chat_${name}_error")
        fail = false
        text(R.string.try_again).performClick()

        // Results: the notice, All albums and each bucket with its count.
        waitFor(string(R.string.cleanup_chat_media_notice))
        composeRule.onNodeWithText(chip(string(R.string.all_albums_2), 5)).assertIsDisplayed()
        composeRule.onNodeWithText(chip("WhatsApp Images", 3)).assertIsDisplayed()
        composeRule.onNodeWithText(chip("WhatsApp Video", 1)).assertExists()
        composeRule.onNodeWithText(chip("Telegram Images", 1)).assertExists()
        assertInside(name, string(R.string.cleanup_chat_media_notice), string(R.string.albums), string(R.string.select_all), string(R.string.filter), string(R.string.sort))
        save("chat_${name}_results")

        // A bucket: Select All marks it; All albums shows its marks only among the rest.
        composeRule.onNodeWithText(chip("WhatsApp Images", 3)).performScrollTo().performClick()
        composeRule.runOnIdle { assertEquals(3, vm.visible.value!!.size) }
        text(R.string.select_all).performClick()
        composeRule.onNodeWithText(deleteBar(3)).assertIsDisplayed()
        composeRule.onNodeWithText(chip("Telegram Images", 1)).performScrollTo().performClick()
        composeRule.onNodeWithText(deleteBar(0)).assertExists()
        composeRule.onNodeWithText(chip(string(R.string.all_albums_2), 5)).performScrollTo().performClick()
        composeRule.onNodeWithText(deleteBar(3)).assertIsDisplayed()

        // The media filter: Videos.
        text(R.string.filter).performClick()
        text(R.string.videos).performClick()
        composeRule.runOnIdle { assertEquals(listOf(4L), vm.visible.value!!.map { it.id }) }
        text(R.string.filter).performClick()
        text(R.string.all).performClick()

        // Albums: the chat folders are checked; Cancel changes nothing.
        text(R.string.albums).performClick()
        waitFor(string(R.string.chat_albums))
        row(chip("WhatsApp Images", 2)).assertIsOn()
        row(chip("Camera", 1)).assertIsOff()
        save("chat_${name}_albums", composeRule.onNode(isDialog()))
        text(R.string.cancel).performClick()
        composeRule.runOnIdle { assertEquals(null, vm.albumsDraft.value) }

        // Albums: only the camera folder. Done saves it, and the list has no chat media.
        text(R.string.albums).performClick()
        waitFor(string(R.string.chat_albums))
        listOf(chip("WhatsApp Images", 2), chip("Sent", 1), chip("WhatsApp Video", 1), chip("Telegram Images", 1), chip("Camera", 1))
            .forEach { row(it).performClick() }
        text(R.string.done).performClick()
        waitFor(chip("Camera", 1))
        composeRule.runOnIdle { assertEquals(listOf(6L), vm.visible.value!!.map { it.id }) }
        save("chat_${name}_camera_only")
        composeRule.runOnIdle { assertEquals(setOf("DCIM/Camera/"), runBlocking { preferences.get(PrefKeys.chatAlbumIDs) }) }

        // An empty choice: No Matching Media, and its Albums button opens the dialog.
        runBlocking { preferences.set(PrefKeys.chatAlbumIDs, emptySet()) }
        waitFor(string(R.string.no_matching_media))
        text(R.string.choose_albums_or_change_your_filters).assertIsDisplayed()
        composeRule.waitUntil(5_000) { vm.items.value?.isEmpty() == true }
        save("chat_${name}_empty")
        // One Albums button: the notice drops its own here.
        composeRule.onAllNodesWithText(string(R.string.albums)).assertCountEquals(1)
        text(R.string.albums).performClick()
        waitFor(string(R.string.chat_albums))
        text(R.string.cancel).performClick()

        partial = true
        waitFor(string(R.string.limited_photo_access))
        save("chat_${name}_partial")
    }

    @Test fun light() = render("light", Appearance.Light)

    @Test fun dark() = render("dark", Appearance.Dark)

    @Test @Config(qualifiers = "+ar") fun arabic() = render("ar", Appearance.System)

    @Test @Config(fontScale = 2f) fun largeFont() = render("font200", Appearance.Light)
}
