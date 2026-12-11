package com.sakshammittal.tidybyte.feature.cleanup.textphotos

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sakshammittal.tidybyte.R
import com.sakshammittal.tidybyte.core.analysis.api.TextAmount
import com.sakshammittal.tidybyte.core.data.api.CleanupKind
import com.sakshammittal.tidybyte.core.designsystem.theme.Appearance
import com.sakshammittal.tidybyte.core.designsystem.theme.TidyTheme
import com.sakshammittal.tidybyte.core.platform.Formatters
import com.sakshammittal.tidybyte.core.media.api.AccessState
import com.sakshammittal.tidybyte.core.media.api.MediaAccess
import com.sakshammittal.tidybyte.core.media.delete.CleanupDeleteFlow
import com.sakshammittal.tidybyte.fakes.FakeAccessRepository
import com.sakshammittal.tidybyte.fakes.FakeCleanupLedger
import com.sakshammittal.tidybyte.fakes.FakeMediaMutations
import com.sakshammittal.tidybyte.fakes.FakeMediaRepository
import com.sakshammittal.tidybyte.fakes.FakeScanRepository
import com.sakshammittal.tidybyte.fakes.FakeThumbnailLoader
import com.sakshammittal.tidybyte.fakes.mediaItem
import com.sakshammittal.tidybyte.feature.cleanup.common.ItemSort
import java.io.File
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlinx.coroutines.CompletableDeferred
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
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

/**
 * AND-30 on screen in light, dark, Arabic and 200 % font: idle with its footnote, scanning, results per age, the
 * "All Clear" age, the notes on skipped and failed photos, Sort, New Scan, Review in Swipe and a delete under the
 * TextPhotos ledger kind. With `TIDY_SCREENSHOTS=/abs/dir` it also writes PNGs.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [30], qualifiers = "w412dp-h915dp-xhdpi")
class TextPhotosRenderTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val outDir: File? = System.getenv("TIDY_SCREENSHOTS")?.let(::File)?.also { it.mkdirs() }
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var tick = 0L
    private val scans = FakeScanRepository(scope) { ++tick }
    private val access = FakeAccessRepository()
    private val mutations = FakeMediaMutations()
    private val ledger = FakeCleanupLedger()
    private val media = FakeMediaRepository()
    private val flow = CleanupDeleteFlow(media, access, mutations, ledger)
    private val thumbnails = FakeThumbnailLoader(thumbnail = {
        Bitmap.createBitmap(40, 30, Bitmap.Config.ARGB_8888).apply { eraseColor(0xFF5A7D8E.toInt()) }.asImageBitmap()
    })

    private val zone = ZoneId.systemDefault()
    private val scannedAt = ZonedDateTime.of(2026, 3, 31, 10, 0, 0, 0, zone)
    private fun ago(days: Long) = scannedAt.minusDays(days).toInstant().toEpochMilli()

    // Text photos 3 weeks, 2 months and 5 months old; a plain photo; one with no image; one that fails to read.
    private val weeks3 = mediaItem(1, dateTakenMs = ago(21), sizeBytes = 3_000_000)
    private val months2 = mediaItem(2, dateTakenMs = ago(60), sizeBytes = 1_000_000)
    private val months5 = mediaItem(3, dateTakenMs = ago(150), sizeBytes = 2_000_000)
    private val plain = mediaItem(4, dateTakenMs = ago(60))
    private val noImage = mediaItem(5, dateTakenMs = ago(60))
    private val unreadable = mediaItem(6, dateTakenMs = ago(60))
    private var hold: CompletableDeferred<Unit>? = null

    private val scanner = TextPhotoScanner { item ->
        hold?.await()
        when (item) {
            weeks3, months2, months5 -> TextAmount(120, 6, 0.3f)
            plain -> TextAmount(5, 1, 0.01f)
            noImage -> null
            else -> TextAmount(0, 0, 0f, succeeded = false)
        }
    }

    private val reviews = mutableListOf<Pair<List<String>, String>>()

    @After
    fun tearDown() = scope.cancel()

    private fun string(id: Int) = context.getString(id)
    private fun plural(id: Int, n: Int) = context.resources.getQuantityString(id, n, n)
    private fun text(id: Int) = composeRule.onNodeWithText(string(id))
    private fun waitFor(value: String) = composeRule.waitUntil(5_000) { composeRule.onAllNodes(hasText(value)).fetchSemanticsNodes().isNotEmpty() }

    private fun save(name: String) {
        val dir = outDir ?: return
        composeRule.waitForIdle()
        val bitmap = composeRule.onRoot().captureToImage().asAndroidBitmap()
        File(dir, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun assertInside(name: String, vararg labels: String) {
        val root = composeRule.onRoot().fetchSemanticsNode().boundsInRoot
        labels.forEach { label ->
            composeRule.onAllNodesWithText(label).fetchSemanticsNodes().forEach {
                assertTrue("$name '$label' ${it.boundsInRoot} inside $root", it.boundsInRoot.left >= 0f && it.boundsInRoot.right <= root.right)
            }
        }
    }

    /** Opens the age menu (its button shows [from]) and picks [to]. */
    private fun chooseAge(from: Int, to: Int) {
        text(from).performClick()
        text(to).performClick()
    }

    private fun render(name: String, appearance: Appearance) {
        media.library = listOf(weeks3, months2, months5, plain, noImage, unreadable)
        val vm = TextPhotosViewModel(SavedStateHandle(), scans, media, access, flow, scope, scanner) { scannedAt.toInstant().toEpochMilli() }
        composeRule.setContent {
            TidyTheme(appearance) { TextPhotosScreen(vm, scans, thumbnails, onBack = {}, onReviewInSwipe = { keys, deck -> reviews += keys to deck }) }
        }

        // Idle: the explainer, what the scan leaves out, Start Scan.
        text(R.string.notes_tickets_receipts_and_boards_you_photographed_are_often).assertIsDisplayed()
        text(R.string.screenshots_and_favorites_are_not_included).assertIsDisplayed()
        save("textphotos_${name}_idle")
        hold = CompletableDeferred()
        text(R.string.start_scan).performClick()
        waitFor(string(R.string.cancel))
        save("textphotos_${name}_scanning")
        hold!!.complete(Unit)

        // 1 month (the default): the 2- and 5-month photos, oldest first, and the two notes.
        waitFor(plural(R.plurals.n_text_photo, 2))
        composeRule.onNodeWithText(plural(R.plurals.platform_n_photo_had_no_local_analysis_image, 1)).assertIsDisplayed()
        composeRule.onNodeWithText(plural(R.plurals.n_photo_could_not_be_analyzed, 1)).assertIsDisplayed()
        assertInside(name, string(R.string.older_than_1_month), string(R.string.new_scan), string(R.string.review_with_swipe), string(R.string.sort))
        save("textphotos_${name}_results")

        // 2 weeks: all three. Select All, then 3 months: only the 5-month mark stays.
        chooseAge(R.string.older_than_1_month, R.string.older_than_2_weeks)
        waitFor(plural(R.plurals.n_text_photo, 3))
        text(R.string.select_all).performClick()
        composeRule.runOnIdle { assertEquals(3, vm.selection.value.size) }
        chooseAge(R.string.older_than_2_weeks, R.string.older_than_3_months)
        waitFor(plural(R.plurals.n_text_photo, 1))
        composeRule.runOnIdle { assertEquals(setOf(months5.key), vm.selection.value.keys) }

        // Review in Swipe gets the visible keys and the saved deck of this age.
        text(R.string.review_with_swipe).performClick()
        assertEquals(listOf(listOf(months5.key) to "textPhotos.threeMonths"), reviews)

        // Sort offers Oldest, Newest, Largest.
        text(R.string.sort).performClick()
        text(R.string.largest).assertIsDisplayed()
        text(R.string.newest).performClick()
        composeRule.runOnIdle { assertEquals(ItemSort.Newest, vm.sort.value) }

        // 1 year: nothing this old, and the age choice stays.
        chooseAge(R.string.older_than_3_months, R.string.older_than_1_year)
        waitFor(string(R.string.all_clear))
        text(R.string.no_photos_full_of_text_are_this_old).assertIsDisplayed()
        text(R.string.older_than_1_year).assertIsDisplayed()
        composeRule.onAllNodes(hasText(string(R.string.review_with_swipe))).fetchSemanticsNodes().let { assertEquals(0, it.size) }
        save("textphotos_${name}_none_this_old")

        // New Scan shows the start screen; Start Scan runs again and keeps the age.
        val saves = tick
        text(R.string.new_scan).performClick()
        text(R.string.notes_tickets_receipts_and_boards_you_photographed_are_often).assertIsDisplayed()
        assertEquals(saves, tick)
        text(R.string.start_scan).performClick()
        composeRule.waitUntil(5_000) { tick > saves && scans.progress.value.isEmpty() }
        waitFor(string(R.string.all_clear))
        text(R.string.older_than_1_year).assertIsDisplayed()
    }

    @Test fun light() = render("light", Appearance.Light)

    @Test fun dark() = render("dark", Appearance.Dark)

    @Test @Config(qualifiers = "+ar") fun arabic() = render("ar", Appearance.System)

    @Test @Config(fontScale = 2f) fun largeFont() = render("font200", Appearance.Light)

    /** A delete asks first, trashes the mark, credits the ledger under TextPhotos, and the photo leaves the list. */
    @Test
    fun deleteCreditsTheTextPhotosKind() {
        media.library = listOf(weeks3, months2, months5)
        val vm = TextPhotosViewModel(SavedStateHandle(), scans, media, access, flow, scope, scanner) { scannedAt.toInstant().toEpochMilli() }
        composeRule.setContent { TidyTheme { TextPhotosScreen(vm, scans, thumbnails, onBack = {}, onReviewInSwipe = { _, _ -> }) } }
        text(R.string.start_scan).performClick()
        waitFor(plural(R.plurals.n_text_photo, 2))
        composeRule.runOnIdle { vm.toggle(months2) }
        // The delete bar of ItemToolScreen sends the visible marks.
        composeRule.onNodeWithText(context.resources.getQuantityString(R.plurals.designsystem_delete_n_size, 1, 1, Formatters.fileSize(context, months2.sizeBytes))).performClick()
        composeRule.onNode(isDialog()).assertIsDisplayed()
        composeRule.onNodeWithText(plural(R.plurals.delete_n_item, 1)).performClick()
        waitFor(plural(R.plurals.n_text_photo, 1))
        assertEquals(listOf(FakeMediaMutations.Call.Trash(setOf(months2.key))), mutations.calls.toList())
        assertEquals(listOf(CleanupKind.TextPhotos), ledger.events.value.map { it.kind })
    }

    /**
     * Under partial access a photo that became a favorite still leaves the list ([TextPhotoPolicy.isStale]); one the
     * library does not return stays (SAFE-17). A new view model on the same saved result prunes while it is built.
     */
    @Test
    fun partialAccessStillDropsAFavoritedPhoto() {
        media.library = listOf(weeks3, months2, months5)
        val handle = SavedStateHandle()
        val clock = { scannedAt.toInstant().toEpochMilli() }
        val vm = TextPhotosViewModel(handle, scans, media, access, flow, scope, scanner, clock)
        vm.reload()
        composeRule.waitUntil(5_000) { ShadowLooper.idleMainLooper(); vm.items.value?.size == 3 }
        access.current.value = AccessState(MediaAccess.Partial, canManageMedia = false, canNotify = false)
        media.library = listOf(weeks3, months2.copy(isFavorite = true))
        runBlocking { media.emitChange(changedKeys = setOf(months2.key)) }
        val left = setOf(weeks3.key, months5.key)
        composeRule.waitUntil(5_000) { ShadowLooper.idleMainLooper(); vm.items.value?.mapTo(HashSet()) { it.key } == left }
        val again = TextPhotosViewModel(handle, scans, media, access, flow, scope, scanner, clock)
        composeRule.waitUntil(5_000) { ShadowLooper.idleMainLooper(); again.items.value?.mapTo(HashSet()) { it.key } == left }
    }
}
