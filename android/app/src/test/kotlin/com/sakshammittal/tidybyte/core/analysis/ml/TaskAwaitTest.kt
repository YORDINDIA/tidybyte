package com.sakshammittal.tidybyte.core.analysis.ml

import android.os.Looper
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.android.gms.tasks.CancellationTokenSource
import com.google.android.gms.tasks.TaskCompletionSource
import com.google.android.gms.tasks.Tasks
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

// Robolectric: a Task with a cancellation token touches the main Looper.
@RunWith(AndroidJUnit4::class)
class TaskAwaitTest {
    @Test
    fun resultAndFailure() = runTest {
        assertEquals("ok", Tasks.forResult("ok").await())
        try {
            Tasks.forException<String>(IOException("model")).await()
            fail("expected the task's exception")
        } catch (e: IOException) {
            assertEquals("model", e.message)
        }
    }

    @Test
    fun cancelStopsTheWaitAndALateResultIsIgnored() = runTest {
        val source = TaskCompletionSource<String>()
        val waiting = async(start = CoroutineStart.UNDISPATCHED) { source.task.await() }
        waiting.cancel()
        source.setResult("late")
        assertTrue(waiting.isCancelled)
    }

    @Test
    fun aCanceledTaskCancelsTheCaller() = runTest {
        val token = CancellationTokenSource()
        val waiting = async(start = CoroutineStart.UNDISPATCHED) { TaskCompletionSource<String>(token.token).task.await() }
        token.cancel()
        shadowOf(Looper.getMainLooper()).idle() // the token tells the Task on the main thread
        try {
            waiting.await()
            fail("expected cancellation")
        } catch (_: CancellationException) {
        }
    }
}
