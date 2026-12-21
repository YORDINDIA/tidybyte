package com.sakshammittal.tidybyte.feature.onboarding

import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.graphics.Bitmap
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.core.app.ActivityOptionsCompat
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sakshammittal.tidybyte.R
import com.sakshammittal.tidybyte.core.data.prefs.PrefKeys
import com.sakshammittal.tidybyte.core.designsystem.theme.Appearance
import com.sakshammittal.tidybyte.core.designsystem.theme.TidyTheme
import com.sakshammittal.tidybyte.core.media.api.AccessState
import com.sakshammittal.tidybyte.core.media.api.MediaAccess
import com.sakshammittal.tidybyte.core.platform.rememberMediaAccessRequest
import com.sakshammittal.tidybyte.fakes.FakeAccessRepository
import com.sakshammittal.tidybyte.fakes.testPreferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * AND-43: the first run and the Swipe Guide (PRD §6.4). The pages, Skip, the one access request on page 3, the
 * `hasCompletedOnboarding` flag, and no second request when access is already granted. The gesture demo is a stub
 * here (it lives in feature.swipe); `GesturePreviewTest` covers it.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [30], qualifiers = "w412dp-h915dp-xhdpi")
class OnboardingTest {
    @get:Rule val composeRule = createComposeRule()
    @get:Rule val folder = TemporaryFolder()

    private val outDir: File? = System.getenv("TIDY_SCREENSHOTS")?.let(::File)?.also { it.mkdirs() }
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val preferences by lazy { testPreferences(folder.root, scope) }
    private val access = FakeAccessRepository(AccessState(MediaAccess.None, canManageMedia = false, canNotify = false))
    private val registry = Registry()
    private var done = 0

    @After fun tearDown() = scope.cancel()

    /** Records every launch and answers it at once when [answer] is set. */
    private class Registry : ActivityResultRegistry() {
        val launched = mutableListOf<Any?>()
        var answer: Any? = null

        override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?) {
            launched += input
            answer?.let { dispatchResult(requestCode, it) }
        }
    }

    private fun show(
        withRequest: Boolean = true,
        appearance: Appearance = Appearance.System,
        tester: StateRestorationTester? = null,
        preview: @Composable () -> Unit = { Text(DEMO) },
    ) {
        watchFlag()
        val setContent: (@Composable () -> Unit) -> Unit = tester?.let { it::setContent } ?: composeRule::setContent
        setContent {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides object : ActivityResultRegistryOwner {
                override val activityResultRegistry: ActivityResultRegistry = registry
            }) {
                TidyTheme(appearance) {
                    val request = if (withRequest) rememberMediaAccessRequest(access, preferences) else null
                    OnboardingScreen(access, request, preferences, scope, onDone = { done++ }, gesturePreview = preview)
                }
            }
        }
    }

    private fun text(id: Int) = composeRule.onNodeWithText(context.getString(id))

    private fun page(n: Int) = composeRule.onNodeWithContentDescription(context.getString(R.string.page_n_of_n, n, 3))

    @Volatile private var onboarded = false

    /**
     * Watches the flag from IO. A blocking read on the main thread can deadlock: the screen's own first DataStore read
     * runs on the main dispatcher and holds the store's one-time init.
     */
    private fun watchFlag() {
        scope.launch { preferences.settings.collect { onboarded = it.hasCompletedOnboarding } }
    }

    private fun toLastPage() {
        text(R.string.s_continue).performClick()
        text(R.string.s_continue).performClick()
        page(3).assertExists()
    }

    private fun save(name: String) {
        val dir = outDir ?: return
        composeRule.waitForIdle()
        val bitmap = composeRule.onRoot().captureToImage().asAndroidBitmap()
        File(dir, "onboarding_$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test
    fun continueStepsThroughTheThreePages() {
        show()
        composeRule.onNodeWithText(DEMO).assertIsDisplayed()
        text(R.string.swipe_through_your_library).assertIsDisplayed()
        page(1).assertExists()
        text(R.string.s_continue).performClick()
        text(R.string.nothing_leaves_your_device).assertIsDisplayed()
        page(2).assertExists()
        text(R.string.s_continue).performClick()
        text(R.string.access_to_your_photos).assertIsDisplayed()
        text(R.string.allow_access).assertIsDisplayed()
        assertTrue(registry.launched.isEmpty())
        assertEquals(0, done)
    }

    @Test
    fun skipSetsTheFlagAndAsksNothing() {
        show()
        text(R.string.skip).performClick()
        composeRule.waitUntil { done == 1 && onboarded }
        assertTrue(registry.launched.isEmpty())
    }

    private fun allowAccessFinishesOn(granted: Boolean) {
        registry.answer = access.mediaPermissions.associateWith { granted }
        show()
        toLastPage()
        text(R.string.allow_access).performClick()
        composeRule.waitUntil { done == 1 && onboarded }
        assertEquals(listOf(access.mediaPermissions), registry.launched.map { (it as Array<*>).toList() })
    }

    @Test fun allowAccessRequestsOnceThenFinishesWhenGranted() = allowAccessFinishesOn(granted = true)

    /** A refusal still finishes: the access gate shows its own page after onboarding (PRD §1.4). */
    @Test fun allowAccessRequestsOnceThenFinishesWhenDenied() = allowAccessFinishesOn(granted = false)

    @Test
    fun theButtonWaitsWhileTheSystemDialogIsOpen() {
        show()
        toLastPage()
        text(R.string.allow_access).performClick()
        composeRule.runOnIdle {
            assertEquals(1, registry.launched.size)
            assertEquals(0, done)
        }
        // A second tap does nothing while the dialog is open.
        text(R.string.allow_access).performClick()
        composeRule.runOnIdle { assertEquals(1, registry.launched.size) }
    }

    /** Rotating while the system dialog is open keeps it "open": onboarding does not finish under it. */
    @Test
    fun rotationWhileTheSystemDialogIsOpenDoesNotFinish() {
        val tester = StateRestorationTester(composeRule)
        show(tester = tester)
        toLastPage()
        text(R.string.allow_access).performClick()
        composeRule.runOnIdle { assertEquals(1, registry.launched.size) }
        tester.emulateSavedInstanceStateRestore()
        composeRule.runOnIdle { assertEquals(0, done) }
        text(R.string.allow_access).performClick()
        composeRule.runOnIdle {
            assertEquals(1, registry.launched.size)
            assertEquals(0, done)
        }
    }

    /** The Swipe Guide from Settings: access is already granted, so the last page asks nothing. */
    @Test
    fun withAccessGrantedTheLastButtonIsDoneAndAsksNothing() {
        access.current.value = AccessState(MediaAccess.Full, canManageMedia = false, canNotify = false)
        show()
        toLastPage()
        text(R.string.settings_access_full).assertIsDisplayed()
        text(R.string.platform_tidybyte_reads_your_library_to_find_duplicates_blurry_shots).assertDoesNotExist()
        composeRule.onAllNodes(hasText(context.getString(R.string.allow_access))).assertCountEquals(0)
        text(R.string.done).performClick()
        composeRule.waitUntil { done == 1 && onboarded }
        assertTrue(registry.launched.isEmpty())
    }

    @Test
    fun permanentDenialOpensAppSettingsInsteadOfRequestingAgain() {
        val saved = scope.launch { preferences.set(PrefKeys.hasRequestedMediaAccess, true) }
        composeRule.waitUntil { saved.isCompleted }
        show()
        toLastPage()
        composeRule.waitUntil { composeRule.onAllNodes(hasText(context.getString(R.string.open_settings))).fetchSemanticsNodes().isNotEmpty() }
        text(R.string.open_settings).performClick()
        composeRule.runOnIdle {
            val intent = registry.launched.single() as Intent
            assertEquals(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, intent.action)
            assertEquals(context.packageName, intent.data?.schemeSpecificPart)
            assertEquals(0, done)
        }
    }

    @Test
    fun partialAccessExplainsTheSelectionWithoutRequestingMore() {
        access.current.value = AccessState(MediaAccess.Partial, canManageMedia = false, canNotify = false)
        show()
        toLastPage()
        text(R.string.limited_photo_access).assertIsDisplayed()
        text(R.string.tidybyte_can_only_see_the_photos_you_picked_add_more_wheneve).assertIsDisplayed()
        text(R.string.done).performClick()
        composeRule.waitUntil { done == 1 }
        assertTrue(registry.launched.isEmpty())
    }

    @Test
    fun withoutARequestTheLastButtonIsDone() {
        show(withRequest = false)
        toLastPage()
        text(R.string.done).performClick()
        composeRule.waitUntil { done == 1 }
        assertTrue(registry.launched.isEmpty())
    }

    /** A preview that takes all the height it is given. At 360 x 640 the page text must still sit above the dots. */
    @Test
    @Config(qualifiers = "w360dp-h640dp-xhdpi")
    fun aPreviewThatFillsItsSpaceKeepsThePageTextAboveTheDots() {
        show(preview = { BoxWithConstraints { Box(Modifier.fillMaxWidth().height(maxHeight)) } })
        val body = composeRule.onNodeWithText(context.getString(R.string.review_one_photo_at_a_time_swipe_left_to_delete_right_to_kee))
            .getUnclippedBoundsInRoot()
        val dots = page(1).getUnclippedBoundsInRoot()
        assertTrue("body bottom ${body.bottom} is below the dots top ${dots.top}", body.bottom <= dots.top)
    }

    /** Under the floor the demo keeps the floor height and the text scrolls, so the demo never takes the whole page. */
    @Test
    @Config(qualifiers = "w360dp-h640dp-xhdpi", fontScale = 2f)
    fun aPreviewUnderTheFloorKeepsItsFloorHeight() {
        show(preview = { BoxWithConstraints { Box(Modifier.testTag("demo").fillMaxWidth().height(maxHeight)) } })
        val demo = composeRule.onNodeWithTag("demo").getBoundsInRoot()
        assertTrue("demo height ${demo.bottom - demo.top}", demo.bottom - demo.top <= 240.dp)
    }

    private fun renders(name: String, appearance: Appearance) {
        show(appearance = appearance)
        text(R.string.skip).assertIsDisplayed()
        text(R.string.swipe_through_your_library).assertIsDisplayed()
        save("${name}_1")
        text(R.string.s_continue).performClick()
        text(R.string.nothing_leaves_your_device).assertIsDisplayed()
        save("${name}_2")
        text(R.string.s_continue).performClick()
        text(R.string.access_to_your_photos).assertIsDisplayed()
        text(R.string.allow_access).assertIsDisplayed()
        save("${name}_3")
    }

    @Test fun rendersLight() = renders("light", Appearance.Light)

    @Test fun rendersDark() = renders("dark", Appearance.Dark)

    @Test @Config(qualifiers = "+ar") fun rendersArabic() = renders("ar", Appearance.System)

    @Test @Config(fontScale = 2f) fun rendersLargeFont() = renders("font200", Appearance.Light)

    private companion object {
        const val DEMO = "gesture demo"
    }
}
