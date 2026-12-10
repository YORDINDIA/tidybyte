package com.sakshammittal.tidybyte.feature.settings.review

import android.content.Intent
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sakshammittal.tidybyte.core.data.prefs.PrefKeys
import com.sakshammittal.tidybyte.fakes.testPreferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith

/**
 * AND-42 (PRD §6.2): a milestone is asked once, Rate falls back from `market://` to the web page, and the feedback mail
 * carries no account data. The milestone policy itself is in `ReviewPolicyTest`.
 */
@RunWith(AndroidJUnit4::class)
class ReviewPromptTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val preferences by lazy { testPreferences(tmp.root, appScope) }

    @After
    fun tearDown() = appScope.cancel()

    @Test
    fun aPendingMilestoneIsTakenOnce() = runBlocking {
        preferences.set(PrefKeys.pendingReviewMilestone, true)
        assertTrue(preferences.takeReviewMilestone(nowMs = 5_000L))
        assertFalse("the second take finds nothing", preferences.takeReviewMilestone(nowMs = 6_000L))
        assertEquals(5_000L, preferences.get(PrefKeys.lastReviewPromptAt))
        assertEquals(false, preferences.get(PrefKeys.pendingReviewMilestone))
    }

    @Test
    fun noMilestoneMeansNoAsk() = runBlocking {
        assertFalse(preferences.takeReviewMilestone(nowMs = 5_000L))
        assertEquals(null, preferences.get(PrefKeys.lastReviewPromptAt))
    }

    @Test
    fun rateOpensTheStoreAppWhenItCanAndTheWebPageWhenItCannot() {
        val market = StoreLinks.rateIntent("com.example.app") { true }
        assertEquals("market://details?id=com.example.app", market.dataString)

        val web = StoreLinks.rateIntent("com.example.app") { false }
        assertEquals("https://play.google.com/store/apps/details?id=com.example.app", web.dataString)
        assertEquals(Intent.ACTION_VIEW, web.action)
    }

    @Test
    fun shareOpensTheSystemChooser() {
        assertEquals(Intent.ACTION_CHOOSER, StoreLinks.shareIntent("message").action)
    }

    @Test
    fun feedbackMailGoesToTheFeedbackAddressAndCarriesNoAccountData() {
        val mail = Feedback.mailIntent(
            subject = "TidyByte Feedback",
            prompt = "What got in the way:",
            versionName = "1.0.0",
            release = "14",
            sdk = 34,
        )
        assertEquals(Intent.ACTION_SENDTO, mail.action)
        assertEquals("mailto:${Feedback.ADDRESS}", mail.dataString)
        assertEquals("TidyByte Feedback", mail.getStringExtra(Intent.EXTRA_SUBJECT))
        assertEquals(
            "What got in the way:\n\n---\nTidyByte 1.0.0, Android 14 (API 34)",
            mail.getStringExtra(Intent.EXTRA_TEXT),
        )
    }

    @Test
    fun theSupportRowIsOffInTheStandardBuild() {
        assertFalse(Feedback.SHOW_SUPPORT_LINK)
    }
}
