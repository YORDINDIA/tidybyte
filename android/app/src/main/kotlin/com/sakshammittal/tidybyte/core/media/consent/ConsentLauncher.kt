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
 */
class ConsentLauncher {
    private val mutex = Mutex()
    private var launcher: ActivityResultLauncher<IntentSenderRequest>? = null
    private var pending: CompletableDeferred<Boolean>? = null

    fun attach(activity: ComponentActivity) {
        val registered = activity.registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) {
            pending?.complete(it.resultCode == Activity.RESULT_OK)
            pending = null
        }
        launcher = registered
        activity.lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onDestroy(owner: LifecycleOwner) {
                if (launcher === registered) launcher = null
                // A finished activity never delivers the result: answer "declined" so the caller does not hang.
                if (!activity.isChangingConfigurations) {
                    pending?.complete(false)
                    pending = null
                }
            }
        })
    }

    /** True only on `RESULT_OK`. False when declined, or when no activity is attached. */
    suspend fun launch(sender: IntentSender): Boolean = mutex.withLock {
        val request = CompletableDeferred<Boolean>()
        withContext(Dispatchers.Main.immediate) {
            val current = launcher
            if (current == null) {
                request.complete(false)
            } else {
                pending = request
                current.launch(IntentSenderRequest.Builder(sender).build())
            }
        }
        request.await()
    }
}
