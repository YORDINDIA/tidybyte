package com.sakshammittal.tidybyte.feature.access

import android.Manifest
import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.unit.LayoutDirection
import androidx.core.app.ActivityOptionsCompat
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sakshammittal.tidybyte.R
import com.sakshammittal.tidybyte.core.data.prefs.PrefKeys
import com.sakshammittal.tidybyte.core.designsystem.theme.Appearance
import com.sakshammittal.tidybyte.core.designsystem.theme.TidyTheme
import com.sakshammittal.tidybyte.core.media.api.AccessState
import com.sakshammittal.tidybyte.core.media.api.MediaAccess
import com.sakshammittal.tidybyte.fakes.FakeAccessRepository
import com.sakshammittal.tidybyte.fakes.FakeMediaRepository
import com.sakshammittal.tidybyte.fakes.mediaItem
import com.sakshammittal.tidybyte.fakes.testPreferences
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
import org.robolectric.Shadows.shadowOf

/** AND-06: each access state reaches the right screen through the root gate (PRD §1.4, §2.12). */
@RunWith(AndroidJUnit4::class)
class AccessFlowTest {
    @get:Rule
    val composeRule = createComposeRule()

    @get:Rule
    val folder = TemporaryFolder()

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val preferences by lazy { testPreferences(folder.root, scope) }
    private val media = FakeMediaRepository(listOf(mediaItem(1)))
    private val access = FakeAccessRepository(AccessState(MediaAccess.None, canManageMedia = false, canNotify = false))
    private val registry = TestRegistry()

    @After
    fun tearDown() = scope.cancel()

    /** Records every launch; [answer] is dispatched at once unless it is null. */
    class TestRegistry : ActivityResultRegistry() {
        val launched = mutableListOf<Any?>()
        var answer: Any? = null
        var blocked = false
        private var lastCode = -1

        override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?) {
            if (blocked && input is Array<*>) throw SecurityException("Permission dialog blocked")
            launched += input
            lastCode = requestCode
            answer?.let { dispatchResult(requestCode, it) }
        }

        fun answerLast(result: Any) = dispatchResult(lastCode, result)

        val permissionLaunches get() = launched.filterIsInstance<Array<*>>().size
    }

    private fun show(
        onboarded: Boolean = true,
        rtl: Boolean = false,
        tester: StateRestorationTester? = null,
        appearance: Appearance = Appearance.System,
        emptyLibraryPages: Boolean = true,
    ) {
        val content: @androidx.compose.runtime.Composable () -> Unit = {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides object : ActivityResultRegistryOwner {
                override val activityResultRegistry = registry
            }) {
                TidyTheme(appearance) {
                    val gate = rememberAccessGate(access, media, preferences, onboarded)
                    if (rtl) assertEquals(LayoutDirection.Rtl, LocalLayoutDirection.current)
                    AccessGated(gate, emptyLibraryPages) { Text("library") }
                }
            }
        }
        if (tester != null) tester.setContent(content) else composeRule.setContent(content)
    }

    private fun text(id: Int) = composeRule.onNodeWithText(context.getString(id))

    private fun setAccess(media: MediaAccess) {
        access.current.value = AccessState(media, canManageMedia = false, canNotify = false)
    }

    @Test
    fun noAccessShowsThePermissionPageNotTheContent() {
        show()
        text(R.string.tidybyte_needs_your_photos).assertIsDisplayed()
        text(R.string.allow_access).assertIsDisplayed()
        composeRule.onNodeWithText("library").assertDoesNotExist()
    }

    @Test
    @org.robolectric.annotation.Config(qualifiers = "w320dp-h480dp", fontScale = 2f)
    fun accessButtonStaysOnScreenWithLargeTextAndShortHeight() {
        show()
        text(R.string.allow_access).assertIsDisplayed().performClick()
        composeRule.runOnIdle { assertEquals(1, registry.permissionLaunches) }
    }

    @Test
    fun allowAccessShowsTheSystemDialogThenTheContent() {
        show()
        text(R.string.allow_access).performClick()
        composeRule.runOnIdle {
            assertEquals(listOf(access.mediaPermissions), registry.launched.map { (it as Array<*>).toList() })
            val refreshes = access.refreshCalls
            registry.answerLast(access.mediaPermissions.associateWith { true })
            assertTrue(access.refreshCalls > refreshes)
            setAccess(MediaAccess.Full)
        }
        composeRule.onNodeWithText("library").assertIsDisplayed()
    }

    /** Back or Cancel in the first dialog: all false, no rationale before or after. The page keeps Allow Access. */
    @Test
    fun backInTheFirstDialogKeepsAllowAccess() {
        registry.answer = access.mediaPermissions.associateWith { false }
        show()
        text(R.string.allow_access).performClick()
        composeRule.waitForIdle()
        text(R.string.allow_access).assertIsDisplayed()
        assertEquals(null, runBlocking { preferences.get(PrefKeys.hasRequestedMediaAccess) })
    }

    /**
     * PRD §1.4: when the dialog no longer shows (no rationale, a second answer of all false), the page offers Open
     * Settings, so Allow Access is never a dead button.
     */
    @Test
    fun deniedForeverShowsOpenSettings() {
        registry.answer = access.mediaPermissions.associateWith { false }
        show()
        text(R.string.allow_access).performClick()
        composeRule.waitForIdle()
        text(R.string.allow_access).performClick()
        composeRule.waitUntil { composeRule.onAllNodes(hasText(R.string.open_settings)).fetchSemanticsNodes().isNotEmpty() }
        text(R.string.photo_access_is_off).assertIsDisplayed()
        registry.answer = null
        text(R.string.open_settings).assertIsDisplayed().performClick()
        composeRule.runOnIdle {
            val intent = registry.launched.last() as Intent
            assertEquals(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, intent.action)
            assertEquals(context.packageName, intent.data?.schemeSpecificPart)
        }
    }

    /** A refusal the system can still ask about again keeps Allow Access. */
    @Test
    fun deniedWithRationaleKeepsAllowAccess() {
        shadowOf(context.packageManager).setShouldShowRequestPermissionRationale(access.mediaPermissions.first(), true)
        registry.answer = access.mediaPermissions.associateWith { false }
        show()
        text(R.string.allow_access).performClick()
        composeRule.waitUntil { runBlocking { preferences.get(PrefKeys.hasRequestedMediaAccess) } == true }
        composeRule.waitForIdle()
        text(R.string.allow_access).assertIsDisplayed()
        text(R.string.tidybyte_needs_your_photos).assertIsDisplayed()
    }

    @Test
    fun blockedLaunchFallsBackToSettingsWithoutRecordingARefusal() {
        val tester = StateRestorationTester(composeRule)
        registry.blocked = true
        show(tester = tester)
        text(R.string.allow_access).performClick()
        text(R.string.open_settings).assertIsEnabled().performClick()
        composeRule.runOnIdle {
            val intent = registry.launched.single() as Intent
            assertEquals(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, intent.action)
        }
        assertEquals(null, runBlocking { preferences.get(PrefKeys.hasRequestedMediaAccess) })
        tester.emulateSavedInstanceStateRestore()
        text(R.string.open_settings).assertIsEnabled()
        registry.blocked = false
        media.library = emptyList()
        setAccess(MediaAccess.Partial)
        composeRule.waitUntil { registry.permissionLaunches == 1 }
    }

    /** An interrupted request (empty result) is no answer: the page must not jump to Open Settings. */
    @Test
    fun interruptedRequestDoesNotCountAsAsked() {
        registry.answer = emptyMap<String, Boolean>()
        show()
        text(R.string.allow_access).performClick()
        composeRule.waitForIdle()
        text(R.string.allow_access).assertIsDisplayed()
        assertEquals(null, runBlocking { preferences.get(PrefKeys.hasRequestedMediaAccess) })
    }

    /** A rotation while the system dialog is open: the request stays open until the dialog answers. */
    @Test
    fun anOpenRequestSurvivesRotation() {
        val tester = StateRestorationTester(composeRule)
        show(tester = tester)
        text(R.string.allow_access).performClick()
        tester.emulateSavedInstanceStateRestore()
        composeRule.waitForIdle()
        text(R.string.allow_access).assertIsNotEnabled()
        composeRule.runOnIdle { registry.answerLast(emptyMap<String, Boolean>()) }
        text(R.string.allow_access).assertIsEnabled()
        assertEquals(1, registry.permissionLaunches)
    }

    /** `AppContainer.onResume` refreshes access before the lifecycle's ON_RESUME: the gate does not read it again. */
    @Test
    fun resumeLeavesTheAccessRefreshToTheApp() {
        show()
        composeRule.waitForIdle()
        assertEquals(0, access.refreshCalls)
    }

    /** SWIPE-09, SAFE-17: partial access with nothing selected opens the picker once per launch, also across rotation. */
    @Test
    fun safe17_partialWithNothingSelectedOpensPickerOncePerLaunch() {
        setAccess(MediaAccess.Partial)
        media.library = emptyList()
        val tester = StateRestorationTester(composeRule)
        show(tester = tester)
        composeRule.waitUntil { registry.permissionLaunches == 1 }
        composeRule.runOnIdle { registry.answerLast(mapOf(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED to true)) }
        tester.emulateSavedInstanceStateRestore()
        composeRule.waitForIdle()
        assertEquals(1, registry.permissionLaunches)
        // The user picked nothing: the Select Photos page, not the empty content (SWIPE-09).
        text(R.string.no_photos_shared_yet).assertIsDisplayed()
        composeRule.onNodeWithText("library").assertDoesNotExist()
    }

    /** SWIPE-09: Select Photos opens the picker again; once the user picks some, the content shows. */
    @Test
    fun selectPhotosPageOpensThePickerAndShowsTheSelection() {
        setAccess(MediaAccess.Partial)
        media.library = emptyList()
        show(onboarded = false)
        text(R.string.no_photos_shared_yet).assertIsDisplayed()
        text(R.string.access_select_photos).performScrollTo().performClick()
        composeRule.runOnIdle {
            assertEquals(1, registry.permissionLaunches)
            media.library = listOf(mediaItem(1))
            registry.answerLast(mapOf(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED to true))
        }
        composeRule.onNodeWithText("library").assertIsDisplayed()
    }

    @Test
    fun selectPhotosPageRetryAndSettingsWork() {
        setAccess(MediaAccess.Partial)
        media.library = emptyList()
        show(onboarded = false)
        text(R.string.open_settings).performScrollTo().performClick()
        composeRule.runOnIdle {
            assertEquals(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, (registry.launched.single() as Intent).action)
            media.library = listOf(mediaItem(1))
        }
        text(R.string.try_again).performScrollTo().performClick()
        composeRule.onNodeWithText("library").assertIsDisplayed()
    }

    @Test
    fun partialWithPhotosDoesNotOpenThePicker() {
        setAccess(MediaAccess.Partial)
        media.library = listOf(mediaItem(1))
        show()
        composeRule.waitForIdle()
        assertEquals(0, registry.permissionLaunches)
    }

    @Test
    fun pickerWaitsForOnboarding() {
        setAccess(MediaAccess.Partial)
        media.library = emptyList()
        show(onboarded = false)
        composeRule.waitForIdle()
        assertEquals(0, registry.permissionLaunches)
    }

    @Test
    fun fullAccessShowsTheContent() {
        setAccess(MediaAccess.Full)
        show()
        composeRule.onNodeWithText("library").assertIsDisplayed()
        assertEquals(0, registry.permissionLaunches)
    }

    @Test
    @org.robolectric.annotation.Config(qualifiers = "ar")
    fun permissionPageRendersRightToLeft() {
        show(rtl = true)
        composeRule.onNode(androidx.compose.ui.test.hasClickAction()).assertIsDisplayed()
    }

    /** PRD §2.12 `accessReturnedNothing`: full access and an empty library show the reset steps, and Try Again recounts. */
    @Test
    fun fullAccessWithNothingShowsNoPhotosFound() {
        setAccess(MediaAccess.Full)
        media.library = emptyList()
        show(appearance = Appearance.Dark)
        text(R.string.no_photos_found).assertIsDisplayed()
        text(R.string.come_back_here_and_tap_try_again).assertIsDisplayed()
        text(R.string.open_settings).performScrollTo().performClick()
        composeRule.runOnIdle {
            assertEquals(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, (registry.launched.single() as Intent).action)
            media.library = listOf(mediaItem(1))
        }
        text(R.string.try_again).performScrollTo().performClick()
        composeRule.onNodeWithText("library").assertIsDisplayed()
    }

    /** Recently deleted works with an empty library, so it skips the empty-library pages. */
    @Test
    fun emptyLibraryPagesCanBeSkipped() {
        setAccess(MediaAccess.Full)
        media.library = emptyList()
        show(emptyLibraryPages = false)
        composeRule.onNodeWithText("library").assertIsDisplayed()
    }

    @Test
    fun permissionPageRendersInDark() {
        show(appearance = Appearance.Dark)
        text(R.string.tidybyte_needs_your_photos).assertIsDisplayed()
        text(R.string.allow_access).assertIsDisplayed()
    }

    private fun hasText(id: Int) = androidx.compose.ui.test.hasText(context.getString(id))
}
