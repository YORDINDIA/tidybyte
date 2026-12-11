package com.sakshammittal.tidybyte.core.data.scan

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sakshammittal.tidybyte.core.data.api.Saved
import com.sakshammittal.tidybyte.core.data.api.ScanRun
import com.sakshammittal.tidybyte.core.media.api.CleanupTool
import com.sakshammittal.tidybyte.core.media.api.CleanupTool.Blurry
import com.sakshammittal.tidybyte.core.media.api.CleanupTool.Duplicates
import com.sakshammittal.tidybyte.core.media.api.CleanupTool.Screenshots
import com.sakshammittal.tidybyte.core.media.api.CleanupTool.Similar
import com.sakshammittal.tidybyte.core.media.api.MediaAccess
import com.sakshammittal.tidybyte.fakes.FakeAccessRepository
import com.sakshammittal.tidybyte.fakes.FakeMediaRepository
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.builtins.serializer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith

/**
 * One test per rule of the scan runner (iOS `ScanRunner`, `ScanResults`). Each step of a scan is driven
 * through [Script], so the test knows the block has run before it asserts; the clock is [now].
 */
@RunWith(AndroidJUnit4::class)
class ScanRepositoryTest {
    @get:Rule val tmp = TemporaryFolder()
    private val store by lazy { SavedScanStore(File(tmp.root, "scans")) }
    private val media = FakeMediaRepository()
    private val access = FakeAccessRepository()
    private var now = 0L
    private val int = Int.serializer()

    private fun TestScope.repository() = DefaultScanRepository(backgroundScope, store, media, access) { now }

    /** Runs one step of a scan block at a time; the block returns [result] once [finish] is called. */
    private class Script(val result: Int = 0) {
        private val steps = Channel<suspend ScanRun<Int>.() -> Unit>()
        private val done = Channel<Unit>()

        val block: suspend ScanRun<Int>.() -> Int = {
            for (step in steps) {
                step()
                done.send(Unit)
            }
            result
        }

        suspend fun step(action: suspend ScanRun<Int>.() -> Unit) {
            steps.send(action)
            done.receive()
        }

        fun finish() = steps.close()
    }

    private suspend fun DefaultScanRepository.awaitResult(tool: CleanupTool, stamp: String) =
        result(tool, stamp, Int.serializer()).filterNotNull().first()

    /** Starts a scan that returns its `resumeFrom`, and waits for it: what a restart would resume from. */
    private suspend fun DefaultScanRepository.resumeValue(tool: CleanupTool, stamp: String): Int {
        val resumed = CompletableDeferred<Int>()
        start(tool, stamp, int, int) { (resumeFrom ?: -1).also { resumed.complete(it) } }
        return resumed.await()
    }

    @Test
    fun restartCancelsTheOldRunAndToolsRunApart() = runTest {
        val scans = repository()
        val firstStarted = CompletableDeferred<Unit>()
        val firstCancelled = CompletableDeferred<Unit>()
        scans.start(Blurry, "s1", int, int) {
            firstStarted.complete(Unit)
            try {
                awaitCancellation()
            } finally {
                firstCancelled.complete(Unit)
            }
        }
        val other = Script(result = 9)
        scans.start(Similar, "s1", int, int, other.block)
        firstStarted.await()

        scans.start(Blurry, "s1", int, int) { 2 }

        firstCancelled.await()
        assertEquals(2, scans.awaitResult(Blurry, "s1").value)
        scans.progress.first { it.keys == setOf(Similar) }
        other.finish()
        assertEquals(9, scans.awaitResult(Similar, "s1").value)
        scans.progress.first { it.isEmpty() }
    }

    @Test
    fun progressIsThrottledToOnePercentSteps() = runTest {
        val scans = repository()
        val script = Script()
        scans.start(Blurry, "s1", int, int, script.block)
        val published = mutableListOf<Float?>()
        for (fraction in listOf(0.004f, 0.011f, 0.019f, 0.5f, 0.505f, 2f)) {
            script.step { progress(fraction) }
            published += scans.progress.value[Blurry]
        }
        assertEquals(listOf(0f, 0.01f, 0.01f, 0.5f, 0.5f, 1f), published)
        script.finish()
    }

    @Test
    fun checkpointsAreWrittenAtMostOncePerTenSeconds() = runTest {
        val scans = repository()
        val script = Script()
        scans.start(Blurry, "s1", int, int, script.block)
        val onDisk = mutableListOf<Int?>()
        for ((atMs, state) in listOf(0L to 1, 5_000L to 2, 10_000L to 3, 19_999L to 4, 20_000L to 5)) {
            now = atMs
            script.step { checkpoint(state) }
            onDisk += store.load("blurry.progress", "s1", int)?.value
        }
        assertEquals(listOf(null, null, 3, 3, 5), onDisk)
        script.finish()
    }

    @Test
    fun cancelWritesTheLastCheckpoint() = runTest {
        val scans = repository()
        val script = Script()
        scans.start(Blurry, "s1", int, int, script.block)
        script.step { checkpoint(7) }

        scans.cancel(Blurry)

        assertEquals(emptyMap<CleanupTool, Float>(), scans.progress.value)
        assertEquals(7, scans.resumeValue(Blurry, "s1"))
    }

    @Test
    fun resumeOnlyFromACheckpointWithTheSameStamp() = runTest {
        val scans = repository()
        store.save("blurry.progress", "s1", 4, int)
        assertEquals(-1, scans.resumeValue(Blurry, "s2"))
        store.save("blurry.progress", "s1", 4, int)
        assertEquals(4, scans.resumeValue(Blurry, "s1"))
    }

    @Test
    fun cancelWithDropCheckpointStartsOver() = runTest {
        val scans = repository()
        val script = Script()
        scans.start(Blurry, "s1", int, int, script.block)
        now = 10_000
        script.step { checkpoint(7) }
        scans.cancel(Blurry, dropCheckpoint = true)
        assertEquals(-1, scans.resumeValue(Blurry, "s1"))

        // A restart that is still waiting for the old run to unwind drops the checkpoint that run writes.
        val unwinding = Script()
        scans.start(Blurry, "s1", int, int, unwinding.block)
        unwinding.step { checkpoint(8) }
        scans.start(Blurry, "s1", int, int) { resumeFrom ?: -1 }
        scans.cancel(Blurry, dropCheckpoint = true)
        assertEquals(-1, scans.resumeValue(Blurry, "s1"))

        // With no run, the saved checkpoint goes too.
        store.save("similar.progress", "s1", 3, int)
        scans.cancel(Similar, dropCheckpoint = true)
        assertEquals(-1, scans.resumeValue(Similar, "s1"))
    }

    @Test
    fun theResultIsSavedWithItsStamp() = runTest {
        now = 1_234
        val scans = repository()
        val script = Script(result = 12)
        scans.start(Duplicates, "exact", int, int, script.block)
        now = 20_000
        script.step { checkpoint(1) }
        script.finish()

        assertEquals(Saved(12, 20_000L), scans.awaitResult(Duplicates, "exact"))
        assertNull(scans.result(Duplicates, "visual", int).first())
        // A new process reads it from disk; the finished run left no checkpoint behind.
        assertEquals(Saved(12, 20_000L), repository().awaitResult(Duplicates, "exact"))
        assertNull(store.load("duplicates.progress", "exact", int))
    }

    @Test
    fun scanCountsExpireOnALibraryChangeAndDerivedCountsSurvive() = runTest {
        val scans = repository()
        scans.start(Duplicates, "s1", int, int) {
            recordCount(4)
            0
        }
        scans.awaitResult(Duplicates, "s1")
        scans.recordCount(Screenshots, 9)
        scans.counts.first { it == mapOf(Duplicates to 4, Screenshots to 9) }

        // A run that started before a change cannot publish its count after it.
        val script = Script()
        scans.start(Blurry, "s1", int, int, script.block)
        script.step {}
        media.emitChange(removedKeys = setOf("external_primary:1"))
        script.step { recordCount(3) }
        script.finish()
        scans.awaitResult(Blurry, "s1")
        scans.recordCount(Similar, 1)

        assertEquals(mapOf(Screenshots to 9, Similar to 1), scans.counts.first { Similar in it })
    }

    /** SAFE-17: under partial access no saved result or checkpoint is restored, and the run saves none. */
    @Test
    fun partialAccessRestoresNothingFromDisk() = runTest {
        val full = repository()
        full.start(Blurry, "s1", int, int) { 5 }
        full.awaitResult(Blurry, "s1")
        store.save("similar.progress", "s1", 3, int)

        access.current.value = access.current.value.copy(media = MediaAccess.Partial)
        val partial = repository()

        assertNull(partial.result(Blurry, "s1", int).first())
        assertEquals(-1, partial.resumeValue(Similar, "s1"))
        // The selection's own result shows in this process, but nothing on disk changed.
        assertNull(store.load("similar", "s1", int))
        assertEquals(3, store.load("similar.progress", "s1", int)?.value)
    }

    @Test
    fun losingFullAccessHidesInMemoryResultsAndCounts() = runTest {
        val scans = repository()
        scans.start(Blurry, "s1", int, int) {
            recordCount(11)
            5
        }
        assertEquals(5, scans.awaitResult(Blurry, "s1").value)
        assertEquals(11, scans.counts.first { Blurry in it }[Blurry])

        access.current.value = access.current.value.copy(media = MediaAccess.Partial)
        assertNull(scans.result(Blurry, "s1", int).first())
        scans.counts.first { Blurry !in it }
        scans.start(Blurry, "s1", int, int) { 7 }
        assertEquals(7, scans.awaitResult(Blurry, "s1").value)
        assertEquals(5, store.load("blurry", "s1", int)?.value)

        access.current.value = access.current.value.copy(media = MediaAccess.None)
        assertNull(scans.result(Blurry, "s1", int).first())
        access.current.value = access.current.value.copy(media = MediaAccess.Full)
        assertEquals(5, scans.awaitResult(Blurry, "s1").value)
        access.current.value = access.current.value.copy(media = MediaAccess.Partial)
        assertNull(scans.result(Blurry, "s1", int).first())
    }

    @Test
    fun permissionChangeDuringScanCannotPublishOrFlushStaleData() = runTest {
        val scans = repository()
        val running = Script(result = 99)
        scans.start(Blurry, "s1", int, int, running.block)
        running.step { checkpoint(13) }

        access.current.value = access.current.value.copy(media = MediaAccess.Partial)
        scans.flush()
        assertNull(store.load("blurry.progress", "s1", int))
        running.finish()
        scans.progress.first { Blurry !in it }
        assertNull(scans.result(Blurry, "s1", int).first())
        assertNull(store.load("blurry", "s1", int))
    }

    @Test
    fun flushWritesThePendingCheckpoint() = runTest {
        val scans = repository()
        val script = Script()
        scans.start(Blurry, "s1", int, int, script.block)
        now = 1_000
        script.step { checkpoint(4) }
        assertNull(store.load("blurry.progress", "s1", int))

        now = 3_000
        scans.flush()

        assertEquals(Saved(4, 3_000L), store.load("blurry.progress", "s1", int))
        script.finish()
    }

    @Test
    fun aFailedScanKeepsItsCheckpointAndReportsTheError() = runTest {
        val scans = repository()
        scans.start(Blurry, "s1", int, int) {
            checkpoint(6)
            error("decoder crashed")
        }
        // The run ends without a result, and the app does not crash.
        scans.progress.first { Blurry !in it }
        assertNull(scans.result(Blurry, "s1", int).first())
        assertEquals("decoder crashed", scans.errors.value[Blurry]?.message)
        // A restart clears the error.
        assertEquals(6, scans.resumeValue(Blurry, "s1"))
        assertEquals(emptyMap<CleanupTool, Throwable>(), scans.errors.value)
    }

    /** A full disk fails every write: the scan still publishes its result, and a checkpoint failure is not an error. */
    @Test
    fun aFullDiskKeepsTheScanAndItsResult() = runTest {
        File(tmp.root, "full").writeText("")
        val scans = DefaultScanRepository(backgroundScope, SavedScanStore(File(tmp.root, "full/scans")), media, access) { now }
        val script = Script(result = 12)
        scans.start(Duplicates, "s1", int, int, script.block)
        script.step { checkpoint(0) }
        now = 10_000
        script.step { checkpoint(1) }
        script.finish()

        assertEquals(Saved(12, 10_000L), scans.awaitResult(Duplicates, "s1"))
        assertEquals(emptyMap<CleanupTool, Throwable>(), scans.errors.value)
    }

    @Test
    fun cancellingWithAnUnwritableCheckpointDoesNotFailTheScanScope() = runTest {
        val blocked = File(tmp.root, "blocked").apply { writeText("") }
        val scans = DefaultScanRepository(backgroundScope, SavedScanStore(File(blocked, "scans")), media, access) { now }
        val script = Script()
        scans.start(Blurry, "s1", int, int, script.block)
        // Below the write interval: the pending checkpoint is first written during cancellation.
        script.step { checkpoint(7) }
        scans.cancel(Blurry)

        // A subsequent scan joins the cancelled scan before loading its checkpoint.
        assertEquals(-1, scans.resumeValue(Blurry, "s1"))
        assertEquals(emptyMap<CleanupTool, Throwable>(), scans.errors.value)
    }

    /** Settings > Clear Saved Scans: results, counts, running scans and their checkpoints all go. */
    @Test
    fun clearForgetsResultsCountsAndRunningScans() = runTest {
        val scans = repository()
        scans.start(Duplicates, "s1", int, int) {
            recordCount(4)
            12
        }
        scans.awaitResult(Duplicates, "s1")
        scans.recordCount(Screenshots, 9)
        scans.counts.first { it == mapOf(Duplicates to 4, Screenshots to 9) }
        val running = Script()
        scans.start(Blurry, "s1", int, int, running.block)
        running.step { checkpoint(6) }
        now = 10_000
        running.step { checkpoint(7) }
        assertEquals(7, store.load("blurry.progress", "s1", int)?.value)

        scans.clear()

        assertNull(scans.result(Duplicates, "s1", int).first())
        assertEquals(emptyMap<CleanupTool, Int>(), scans.counts.first { it.isEmpty() })
        assertEquals(emptyMap<CleanupTool, Float>(), scans.progress.value)
        assertNull(store.load("duplicates", "s1", int))
        assertEquals(-1, scans.resumeValue(Blurry, "s1"))
    }
}
