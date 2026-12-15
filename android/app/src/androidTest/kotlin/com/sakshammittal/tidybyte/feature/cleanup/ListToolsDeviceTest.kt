package com.sakshammittal.tidybyte.feature.cleanup

import android.os.SystemClock
import android.provider.MediaStore
import androidx.activity.compose.setContent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sakshammittal.tidybyte.R
import com.sakshammittal.tidybyte.app.LocalAppContainer
import com.sakshammittal.tidybyte.app.MainActivity
import com.sakshammittal.tidybyte.app.TidyApplication
import com.sakshammittal.tidybyte.core.data.prefs.PrefKeys
import com.sakshammittal.tidybyte.core.designsystem.theme.TidyTheme
import com.sakshammittal.tidybyte.core.media.api.MediaAccess
import com.sakshammittal.tidybyte.core.media.api.MediaItem
import com.sakshammittal.tidybyte.core.media.api.MediaQueries
import com.sakshammittal.tidybyte.core.platform.Formatters
import com.sakshammittal.tidybyte.feature.cleanup.common.ItemSort
import com.sakshammittal.tidybyte.feature.cleanup.largefiles.LargeFilesScreen
import com.sakshammittal.tidybyte.feature.cleanup.screenrecordings.ScreenRecordingsScreen
import com.sakshammittal.tidybyte.feature.cleanup.screenshots.ScreenshotsScreen
import com.sakshammittal.tidybyte.spike.Consent
import com.sakshammittal.tidybyte.spike.Spike
import com.sakshammittal.tidybyte.spike.query
import com.sakshammittal.tidybyte.testing.onboardedRule
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.BeforeClass
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.rules.TestRule
import org.junit.runner.RunWith

/**
 * AND-28, AND-29, AND-26 on a device seeded with `scripts/fixtures/seed.py`: the list tools find the seeded files
 * through the real container, and a delete of 3 screenshots goes through the in-app confirm and the system consent,
 * then Restore puts them back. Logcat tag SPIKE.
 */
@RunWith(AndroidJUnit4::class)
class ListToolsDeviceTest {
    val compose = createAndroidComposeRule<MainActivity>()

    // The compose rule launches MainActivity when it applies, so onboarding is marked before it.
    @get:Rule
    val rules: TestRule = RuleChain.outerRule(onboardedRule()).around(compose)

    private val container get() = (Spike.ctx.applicationContext as TidyApplication).container
    private val res get() = Spike.ctx.resources

    @Before
    fun fullAccess() {
        assumeTrue("needs full read access", container.access.state.value.media == MediaAccess.Full)
    }

    @Test
    fun screenshotsFindsTheSeededFiles() {
        val found = runBlocking { container.media.query(MediaQueries.screenshots) }
        assumeTrue("seed.py screenshots missing", found.any { it.relativePath == "Pictures/Screenshots/" } &&
            found.any { it.relativePath == "DCIM/Screenshots/" })
        show { ScreenshotsScreen(container.media, container.cleanupDelete, container.thumbnails, container.appScope, {}, {}) }
        await(res.getQuantityString(R.plurals.n_screenshots_x, found.size, found.size, total(found)))
    }

    @Test
    fun screenRecordingsFindsTheSeededFiles() {
        val found = runBlocking { container.media.query(MediaQueries.screenRecordings) }
        assumeTrue("seed.py recordings missing", found.any { it.relativePath == "Movies/Screen recordings/" } &&
            found.any { it.relativePath == "DCIM/Screen recordings/" } &&
            found.any { it.displayName.startsWith("screen-") })
        show { ScreenRecordingsScreen(container.media, container.cleanupDelete, container.thumbnails, container.appScope, {}) }
        await(res.getQuantityString(R.plurals.n_items_x, found.size, found.size, total(found)))
    }

    /** SAFE-03, SAFE-04, SAFE-20: nothing leaves before both confirms; the files go to the trash, then come back. */
    @Test
    fun deletes3ScreenshotsThroughTheDialogThenRestores() {
        val found = runBlocking { container.media.query(MediaQueries.screenshots) }
        assumeTrue("needs 3 seeded screenshots", found.size >= 3)
        // The grid is newest first, so the first 3 tiles are these.
        val doomed = ItemSort.Newest.sort(found).take(3)
        show { ScreenshotsScreen(container.media, container.cleanupDelete, container.thumbnails, container.appScope, {}, {}) }
        await(res.getQuantityString(R.plurals.n_screenshots_x, found.size, found.size, total(found)))
        try {
            repeat(3) { compose.onAllNodesWithContentDescription(Spike.ctx.getString(R.string.photo))[it].performClick() }
            compose.onNodeWithText(
                res.getQuantityString(R.plurals.designsystem_delete_n_size, 3, 3, total(doomed)),
            ).performClick()
            assertEquals(0, trashed(doomed))
            compose.onNodeWithText(res.getQuantityString(R.plurals.delete_n_item, 3, 3)).performClick()
            allowConsent("w3b-trash")
            await(res.getQuantityString(R.plurals.cleanup_moved_n_items_to_trash, 3, 3))
            assertEquals(3, trashed(doomed))
            compose.onNodeWithText(Spike.ctx.getString(R.string.cleanup_restore)).performClick()
            allowConsent("w3b-restore")
            waitFor { trashed(doomed) == 0 }
        } finally {
            val keys = doomed.map { it.key }.toSet()
            val left = runBlocking { container.media.trashed().map { it.item }.filter { it.key in keys } }
            if (left.isNotEmpty()) {
                Spike.log("W3B restoring ${left.size} left in the trash")
                Thread { allowConsent("w3b-cleanup") }.start()
                runBlocking { container.mutations.restore(left) }
            }
        }
        assertEquals(0, trashed(doomed))
    }

    @Test
    fun largeFilesAt5MbFindsTheSeededVideos() {
        val seeded = runBlocking { container.media.query(MediaQueries.album("Movies/TBSeed/Large/")) }
        assumeTrue("seed.py large set missing", seeded.size == 3)
        val before = runBlocking { container.preferences.settings.first().largeFileThresholdMB }
        runBlocking { container.preferences.set(PrefKeys.largeFileThresholdMB, 5.0) }
        try {
            show {
                LargeFilesScreen(container.media, container.cleanupDelete, container.thumbnails, container.preferences, container.appScope, {})
            }
            await(Spike.ctx.getString(R.string.min_size_x, Formatters.fileSize(Spike.ctx, 5_000_000)))
            seeded.forEach { compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText(it.displayName)) }
        } finally {
            runBlocking { container.preferences.set(PrefKeys.largeFileThresholdMB, before) }
        }
    }

    private fun show(content: @Composable () -> Unit) {
        compose.runOnUiThread {
            compose.activity.setContent {
                CompositionLocalProvider(LocalAppContainer provides container) { TidyTheme { content() } }
            }
        }
        compose.waitForIdle()
    }

    private fun total(items: List<MediaItem>) = Formatters.fileSize(Spike.ctx, items.sumOf { it.sizeBytes })

    private fun await(text: String) = compose.waitUntil(30_000) {
        compose.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty()
    }

    private fun waitFor(check: () -> Boolean) {
        val end = SystemClock.elapsedRealtime() + 30_000
        while (!check() && SystemClock.elapsedRealtime() < end) SystemClock.sleep(250)
    }

    private fun trashed(items: List<MediaItem>): Int {
        val ids = "_id IN (" + items.joinToString(",") { it.id.toString() } + ")"
        return query(Spike.images, ids, matchTrashed = MediaStore.MATCH_INCLUDE).count { it.trashed == 1 }
    }

    /** Answers the MediaProvider consent with Allow (`docs/SPIKES.md` selectors). With MANAGE_MEDIA no dialog shows. */
    private fun allowConsent(tag: String) {
        val end = SystemClock.elapsedRealtime() + 15_000
        while (SystemClock.elapsedRealtime() < end) {
            Consent.ALLOW.firstNotNullOfOrNull { (_, selector) -> Spike.device.findObject(selector) }?.let {
                Spike.log("$tag consent Allow")
                it.click()
                return
            }
            if (Spike.canManageMedia()) return
            SystemClock.sleep(250)
        }
        Spike.log("$tag no consent dialog in 15 s")
    }

    companion object {
        /** Before the activity starts, so the container reads full access. */
        @BeforeClass
        @JvmStatic
        fun grant() = Spike.grantMediaRead()
    }
}
