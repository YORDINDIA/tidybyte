package com.sakshammittal.tidybyte.core.data.prefs

import com.sakshammittal.tidybyte.fakes.testPreferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ReviewPolicyTest {
    @get:Rule val tmp = TemporaryFolder()
    private val scope = CoroutineScope(Dispatchers.IO + Job())
    private val day = 24L * 60 * 60 * 1000
    private val now = 1_000 * day

    @After
    fun tearDown() = scope.cancel()

    private fun ask(count: Int, last: Long? = null, rated: Boolean = false) =
        Preferences.shouldRequestReview(count, last, rated, now)

    @Test
    fun promptsOnMilestonesAndEveryFiftieth() {
        val prompted = (0..200).filter { ask(it) }
        assertEquals(listOf(1, 3, 10, 25, 50, 100, 150, 200), prompted)
    }

    @Test
    fun waitsSixtyDaysBetweenPrompts() {
        assertFalse(ask(10, last = now - 59 * day))
        assertTrue(ask(10, last = now - 60 * day))
    }

    @Test
    fun neverPromptsAfterRating() {
        assertFalse(ask(1, rated = true))
        assertFalse(ask(50, last = 0, rated = true))
    }

    @Test
    fun recordSuccessfulActionCountsAndAppliesTheCooldown() = runTest {
        val prefs = testPreferences(tmp.root, scope)
        assertTrue(prefs.recordSuccessfulAction(now))
        prefs.set(PrefKeys.lastReviewPromptAt, now)
        assertFalse(prefs.recordSuccessfulAction(now))
        assertFalse(prefs.recordSuccessfulAction(now + day))
        assertEquals(3, prefs.get(PrefKeys.successfulActionCount))

        // iOS reads a stored 0 as "never prompted".
        prefs.set(PrefKeys.lastReviewPromptAt, 0L)
        repeat(6) { prefs.recordSuccessfulAction(now) }
        assertTrue(prefs.recordSuccessfulAction(now))
        assertEquals(10, prefs.get(PrefKeys.successfulActionCount))
    }
}
