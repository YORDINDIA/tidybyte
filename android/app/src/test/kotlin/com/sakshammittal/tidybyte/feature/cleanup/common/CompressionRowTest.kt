package com.sakshammittal.tidybyte.feature.cleanup.common

import com.sakshammittal.tidybyte.core.data.db.CompressionOutcome
import com.sakshammittal.tidybyte.core.work.compression.CompressionProgress
import com.sakshammittal.tidybyte.core.work.compression.CompressionProgress.Phase
import org.junit.Assert.assertEquals
import org.junit.Test

/** The rows of a compression tool from the runner's progress. */
class CompressionRowTest {
    @Test
    fun theCurrentItemExportsOnlyWhileTheBatchRuns() {
        val running = CompressionProgress(Phase.Copying, total = 2, current = "a")
        assertEquals(
            mapOf("a" to CompressionRow.Exporting(0.5f), "b" to CompressionRow.Waiting),
            CompressionRow.of(running, setOf("a", "b"), emptyMap(), emptyMap(), 0.5f),
        )
        // A batch that ended on a throw can keep its current key: no row shows an export after it.
        val done = running.copy(phase = Phase.Done, outcomes = mapOf("b" to CompressionOutcome.Failed))
        assertEquals(mapOf("b" to CompressionRow.Failed), CompressionRow.of(done, setOf("a", "b"), emptyMap(), emptyMap(), 0.5f))
    }
}
