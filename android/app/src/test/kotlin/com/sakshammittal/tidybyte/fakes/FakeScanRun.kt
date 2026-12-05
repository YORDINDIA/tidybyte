package com.sakshammittal.tidybyte.fakes

import com.sakshammittal.tidybyte.core.data.api.ScanRun
import kotlin.coroutines.cancellation.CancellationException

/**
 * A [ScanRun] for a scan function on its own: records progress, checkpoints and the count. With [stopAfter] it
 * throws [CancellationException] at that checkpoint, as a cancel or a process death would stop the run there.
 */
class FakeScanRun<C>(override val resumeFrom: C? = null, private val stopAfter: Int = Int.MAX_VALUE) : ScanRun<C> {
    val progress = mutableListOf<Float>()
    val checkpoints = mutableListOf<C>()
    var count: Int? = null
        private set

    override suspend fun progress(fraction: Float) {
        progress += fraction
    }

    override suspend fun checkpoint(state: C) {
        checkpoints += state
        if (checkpoints.size >= stopAfter) throw CancellationException("stopped at checkpoint ${checkpoints.size}")
    }

    override fun recordCount(count: Int) {
        this.count = count
    }
}
