package com.sakshammittal.tidybyte.feature.swipe.session

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sakshammittal.tidybyte.core.data.db.SwipeDeckEntry
import com.sakshammittal.tidybyte.core.data.db.SwipeRecord
import com.sakshammittal.tidybyte.core.media.api.DeckDecision
import com.sakshammittal.tidybyte.core.media.api.SwipeDecision
import com.sakshammittal.tidybyte.fakes.mediaItem
import com.sakshammittal.tidybyte.feature.swipe.deck.DeckAction
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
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

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class SwipeSessionTest {
    @get:Rule val temp = TemporaryFolder()
    private val library = (1L..4L).map { mediaItem(it, dateTakenMs = (10 - it) * 1000) }
    private lateinit var h: SessionHarness

    @Before fun setUp() = Dispatchers.setMain(StandardTestDispatcher())

    @After fun tearDown() {
        if (::h.isInitialized) h.close()
        Dispatchers.resetMain()
    }

    private fun TestScope.harness() = SessionHarness(this, library, temp.newFolder()).also { h = it }

    @Test
    fun keepWritesADeckRowAndASwipeRecord() = runTest {
        val vm = harness().started()
        val item = vm.top
        vm.swipe(DeckAction.Keep)
        assertEquals(listOf(SwipeDeckEntry("allMedia", item.key, DeckDecision.Keep, 1_000)), h.deck.decisions("allMedia"))
        assertEquals(listOf(item.key), h.deck.swipedKeys())
        assertEquals(1, vm.passed)
        assertEquals(3, vm.upcoming!!.size)
    }
}
