package com.sakshammittal.tidybyte.feature.swipe.decks

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sakshammittal.tidybyte.core.media.api.MediaItem
import com.sakshammittal.tidybyte.core.media.api.SwipeFilter
import com.sakshammittal.tidybyte.fakes.mediaItem
import com.sakshammittal.tidybyte.feature.swipe.session.SessionHarness
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith

/** Largest First (PRD §2.12, AND-20): biggest file first, unknown sizes last (SAFE-19). */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class LargestFirstTest {
    @get:Rule val temp = TemporaryFolder()
    private var harness: SessionHarness? = null

    @Before fun setUp() = Dispatchers.setMain(StandardTestDispatcher())

    @After fun tearDown() {
        harness?.close()
        Dispatchers.resetMain()
    }

    @Test fun largestFirstPutsAnUnknownSizeLast_SAFE19() = runTest {
        val h = harness(
            listOf(
                mediaItem(1, sizeBytes = 5_000_000),
                mediaItem(2, sizeBytes = 0),
                mediaItem(3, sizeBytes = 9_000_000),
                mediaItem(4, sizeBytes = 1_000_000),
                mediaItem(5, mimeType = "video/mp4", sizeBytes = 7_000_000),
            ),
        )
        val vm = h.started(SwipeFilter.LargestFirst)
        // Photos and videos share the deck; the unknown size (0) comes last.
        assertEquals(listOf(3L, 5L, 1L, 4L, 2L), vm.upcoming!!.map { it.item.id })
    }

    private fun TestScope.harness(library: List<MediaItem>): SessionHarness =
        SessionHarness(backgroundScope, library, temp.newFolder()).also { harness = it }
}
