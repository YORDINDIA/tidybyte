package com.sakshammittal.tidybyte.core.media.consent

import android.app.Activity
import android.content.IntentSender
import androidx.activity.ComponentActivity
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Shows MediaStore consent dialogs, one at a time. App-scoped: `MainActivity.onCreate` calls [attach].
 * A result that arrives after rotation reaches the new activity's callback and completes the same request.
 * All attachment and pending-dialog state is confined to the main thread.
 */
class ConsentLauncher {
    private class Attachment(val activity: ComponentActivity) {
        lateinit var launcher: ActivityResultLauncher<IntentSenderRequest>
    }
    private class InFlight(var owner: Attachment?, val answer: CompletableDeferred<Boolean>)

    private val mutex = Mutex()
    private var attached: Attachment? = null
    private var pending: InFlight? = null

    fun attach(activity: ComponentActivity) {
        val attachment = Attachment(activity)
        // Only an activity undergoing configuration change may hand its pending result to its replacement.
        pending?.let {
            if (it.owner == null || it.owner?.activity?.isChangingConfigurations == true) it.owner = attachment
        }
        attachment.launcher = activity.registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) {
            finish(attachment, it.resultCode == Activity.RESULT_OK)
        }
        attached = attachment
        activity.lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onDestroy(owner: LifecycleOwner) {
                if (attached === attachment) attached = null
                if (pending?.owner !== attachment) return
                if (activity.isChangingConfigurations) {
                    pending?.owner = null
                } else {
                    // Only the owner can decline its own unanswered request.
                    finish(attachment, false)
                }
            }
        })
    }

    private fun finish(owner: Attachment, answer: Boolean) {
        val dialog = pending ?: return
        if (dialog.owner !== owner) return
        pending = null
        dialog.answer.complete(answer)
    }

    /** True only on `RESULT_OK`. False when declined, or when no activity is attached. */
    suspend fun launch(sender: IntentSender): Boolean = mutex.withLock {
        val request = withContext(Dispatchers.Main.immediate) {
            val current = attached ?: return@withContext null
            // Cancellation of a caller doesn't dismiss the Android dialog. Don't hand its answer to another caller.
            if (pending != null) return@withContext null
            val dialog = InFlight(current, CompletableDeferred())
            pending = dialog
            try {
                current.launcher.launch(IntentSenderRequest.Builder(sender).build())
            } catch (e: RuntimeException) {
                finish(current, false)
                throw e
            }
            dialog.answer
        }
        request?.await() ?: false
    }
}
