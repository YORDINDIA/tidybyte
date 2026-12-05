package com.sakshammittal.tidybyte.core.analysis.ml

import android.graphics.Rect
import com.google.android.gms.tasks.Task
import java.util.concurrent.Executor
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine

private val direct = Executor(Runnable::run)

/**
 * `Tasks.await` without a blocked thread. Cancel stops the wait only: ML Kit finishes the run and still reads its input
 * bitmap, so a caller must not recycle that bitmap on cancel.
 */
internal suspend fun <T> Task<T>.await(): T = suspendCancellableCoroutine { continuation ->
    // The direct executor: the default listener thread is main, which a blocked main thread never runs.
    addOnCompleteListener(direct) { task ->
        val error = task.exception
        when {
            error != null -> continuation.resumeWithException(error)
            task.isCanceled -> continuation.cancel()
            else -> continuation.resume(task.result)
        }
    }
}

/** The part of [box] inside a [width] x [height] image, as a fraction of the image area. ML Kit boxes can overhang. */
internal fun areaFraction(box: Rect, width: Int, height: Int): Float {
    val w = (minOf(box.right, width) - maxOf(box.left, 0)).coerceAtLeast(0)
    val h = (minOf(box.bottom, height) - maxOf(box.top, 0)).coerceAtLeast(0)
    return w.toFloat() * h / (width.toFloat() * height)
}
