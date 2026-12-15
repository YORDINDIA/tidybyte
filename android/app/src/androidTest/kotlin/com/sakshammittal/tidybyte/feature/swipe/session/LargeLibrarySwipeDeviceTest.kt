package com.sakshammittal.tidybyte.feature.swipe.session

import android.os.SystemClock
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sakshammittal.tidybyte.R
import com.sakshammittal.tidybyte.app.MainActivity
import com.sakshammittal.tidybyte.app.TidyApplication
import com.sakshammittal.tidybyte.spike.Spike
import com.sakshammittal.tidybyte.testing.onboardedRule
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.BeforeClass
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.rules.TestRule
import org.junit.runner.RunWith

/** SP6 on a seeded emulator. SAFE-02 enables Delete only after the top image reached composition. */
@RunWith(AndroidJUnit4::class)
class LargeLibrarySwipeDeviceTest {
    private val compose = createAndroidComposeRule<MainActivity>()

    @get:Rule
    val rules: TestRule = RuleChain.outerRule(onboardedRule()).around(compose)

    @Test
    fun firstCardIsVisibleWithinTwoSecondsOfStartingReview() {
        val container = (Spike.ctx.applicationContext as TidyApplication).container
        val count = runBlocking { container.media.count() }
        assumeTrue("Seed at least 25,000 visible items for SP6", count >= 25_000)
        val start = hasText(Spike.ctx.getString(R.string.not_swiped_yet)) and isEnabled()
        val ready = hasContentDescription(Spike.ctx.getString(R.string.delete_2)) and isEnabled()
        compose.waitUntil(30_000) { compose.onAllNodes(start).fetchSemanticsNodes().isNotEmpty() }
        val before = SystemClock.elapsedRealtime()
        compose.onNode(start).performClick()
        compose.waitUntil(30_000) { compose.onAllNodes(ready).fetchSemanticsNodes().isNotEmpty() }
        val elapsed = SystemClock.elapsedRealtime() - before
        Spike.log("SP6 first card items=$count ms=$elapsed")
        assertTrue("First card took $elapsed ms with $count items", elapsed < 2_000)
    }

    companion object {
        @BeforeClass
        @JvmStatic
        fun grantMediaRead() = Spike.grantMediaRead()
    }
}
