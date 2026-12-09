package com.sakshammittal.tidybyte.feature.settings.review

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.activity.compose.LocalActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.google.android.play.core.review.ReviewManagerFactory
import com.sakshammittal.tidybyte.BuildConfig
import com.sakshammittal.tidybyte.R
import com.sakshammittal.tidybyte.core.data.prefs.PrefKeys
import com.sakshammittal.tidybyte.core.data.prefs.Preferences
import kotlinx.coroutines.launch

/** Store links for Rate and Share. Rate opens the store page, not the in-app review, because a tap must always show something. */
object StoreLinks {
    fun web(packageName: String): String = "https://play.google.com/store/apps/details?id=$packageName"

    /** `market://` when [canOpen] says a store app takes it, else the web page. A device without Play gets the web page. */
    fun rateIntent(packageName: String, canOpen: (Intent) -> Boolean): Intent {
        val market = Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=$packageName"))
        return if (canOpen(market)) market else Intent(Intent.ACTION_VIEW, Uri.parse(web(packageName)))
    }

    fun shareIntent(message: String): Intent = Intent.createChooser(
        Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, message),
        null,
    )
}

/** Feedback mail (PRD §6.2). The body holds the app version and the Android version only: no account, no library data. */
object Feedback {
    const val ADDRESS = "contact@sakshammittal.com"

    /** Off until the Play policy check (PRD §6.2, Wave 7). One flag keeps the Support row out of the standard build. */
    const val SHOW_SUPPORT_LINK = false
    const val SUPPORT_URL = "https://buymeacoffee.com/sakshammittal"

    fun mailIntent(subject: String, prompt: String, versionName: String, release: String, sdk: Int): Intent =
        Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:$ADDRESS"))
            .putExtra(Intent.EXTRA_SUBJECT, subject)
            .putExtra(Intent.EXTRA_TEXT, "$prompt\n\n---\nTidyByte $versionName, Android $release (API $sdk)")
}

/**
 * Consumes a milestone that [Preferences.recordSuccessfulAction] earned. True once; the second call is false. Records
 * the ask time, which starts the 60-day cooldown.
 */
suspend fun Preferences.takeReviewMilestone(nowMs: Long): Boolean {
    if (get(PrefKeys.pendingReviewMilestone) != true) return false
    set(PrefKeys.pendingReviewMilestone, false)
    set(PrefKeys.lastReviewPromptAt, nowMs)
    return true
}

/**
 * Asks Play for its in-app review (Play In-App Review 2.0.2). Play decides whether a sheet shows. Nothing opens when Play
 * cannot ask, and the app never draws its own rating dialog.
 */
fun requestPlayReview(activity: Activity) {
    val manager = ReviewManagerFactory.create(activity)
    manager.requestReviewFlow().addOnCompleteListener { request ->
        if (request.isSuccessful) manager.launchReviewFlow(activity, request.result)
    }
}

/** Asks for the review when the app comes back to the foreground with a milestone pending. */
@Composable
fun ReviewMilestoneOnResume(preferences: Preferences) {
    val activity = LocalActivity.current
    val scope = rememberCoroutineScope()
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        scope.launch {
            if (activity != null && preferences.takeReviewMilestone(System.currentTimeMillis())) requestPlayReview(activity)
        }
    }
}

/** The Share message: the sentence and the store link. */
fun shareMessage(context: Context): String =
    context.getString(R.string.settings_share_message, StoreLinks.web(BuildConfig.APPLICATION_ID))

/** The feedback mail for [context]: the prompt text and the diagnostics line. */
fun feedbackMail(context: Context): Intent = Feedback.mailIntent(
    subject = context.getString(R.string.settings_feedback_subject),
    prompt = context.getString(R.string.settings_feedback_prompt),
    versionName = BuildConfig.VERSION_NAME,
    release = Build.VERSION.RELEASE,
    sdk = Build.VERSION.SDK_INT,
)
