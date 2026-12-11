package com.sakshammittal.tidybyte.testing

import androidx.test.platform.app.InstrumentationRegistry
import com.sakshammittal.tidybyte.app.TidyApplication
import com.sakshammittal.tidybyte.core.data.prefs.PrefKeys
import kotlinx.coroutines.runBlocking
import org.junit.rules.TestRule
import org.junit.runners.model.Statement

/**
 * Marks onboarding done, so the first-run flow does not cover the screen under test. Call it before every launch of
 * MainActivity, or wrap the launching rule with [onboardedRule]. The write finishes before this returns.
 */
fun markOnboarded() {
    val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as TidyApplication
    runBlocking { app.container.preferences.set(PrefKeys.hasCompletedOnboarding, true) }
}

/** Runs [markOnboarded] before the rules inside it, so a rule that launches the activity sees onboarding done. */
fun onboardedRule(): TestRule = TestRule { base, _ ->
    object : Statement() {
        override fun evaluate() {
            markOnboarded()
            base.evaluate()
        }
    }
}
