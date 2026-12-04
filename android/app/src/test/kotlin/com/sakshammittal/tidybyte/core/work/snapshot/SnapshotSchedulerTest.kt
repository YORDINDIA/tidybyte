package com.sakshammittal.tidybyte.core.work.snapshot

import android.content.Context
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.Configuration
import androidx.work.WorkManager
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper
import java.io.IOException
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith

/**
 * The write itself leaves the test dispatcher (Room, file IO), so a started write is counted by
 * `access.refreshCalls`, which the writer bumps before its first suspension, and a finished one by `writes`.
 */
@RunWith(AndroidJUnit4::class)
class SnapshotSchedulerTest {
    @get:Rule val tmp = TemporaryFolder()
    private val f by lazy { SnapshotFixture(tmp.root) }
    private val owner = object : LifecycleOwner {
        val registry = LifecycleRegistry(this)
        override val lifecycle: Lifecycle get() = registry
    }

    @After
    fun tearDown() {
        SnapshotWorker.writer = null
        f.close()
    }

    private fun TestScope.started(): SnapshotScheduler {
        val context = ApplicationProvider.getApplicationContext<Context>()
        WorkManagerTestInitHelper.initializeTestWorkManager(context, Configuration.Builder().setExecutor(SynchronousExecutor()).build())
        return SnapshotScheduler(backgroundScope, f.media, f.writer, WorkManager.getInstance(context)).also {
            it.start(owner.lifecycle)
            runCurrent()
        }
    }

    @Test
    fun aLibraryChangeWritesAfter1500MsOfQuiet() = runTest {
        started()
        f.media.emitChange()
        advanceTimeBy(1_499)
        runCurrent()
        assertEquals(0, f.access.refreshCalls)
        advanceTimeBy(1)
        runCurrent()
        assertEquals(1, f.access.refreshCalls)
        f.writes.receive()

        // Two changes 1000 ms apart make one write, 1500 ms after the second.
        f.media.emitChange()
        advanceTimeBy(1_000)
        f.media.emitChange()
        advanceTimeBy(1_499)
        runCurrent()
        assertEquals(1, f.access.refreshCalls)
        advanceTimeBy(1)
        runCurrent()
        assertEquals(2, f.access.refreshCalls)
        f.writes.receive()
    }

    @Test
    fun theForegroundCheckWritesOncePerDay() = runTest {
        val scheduler = started()
        owner.registry.currentState = Lifecycle.State.STARTED
        f.writes.receive()
        assertTrue(f.writer.hasToday())

        scheduler.runDailyIfNeeded()
        assertEquals(1, f.access.refreshCalls)

        f.now = f.now.plusDays(1)
        scheduler.runDailyIfNeeded()
        assertEquals(2, f.access.refreshCalls)
        f.writes.receive()
    }

    @Test
    fun aFailedWriteKeepsTheChangeCollectorAlive() = runTest {
        started()
        f.deviceError = IOException("volume gone")
        f.media.emitChange()
        advanceTimeBy(1_500)
        runCurrent()
        // The read throws in the same step that sent this signal.
        f.deviceReads.receive()

        f.deviceError = null
        f.media.emitChange()
        advanceTimeBy(1_500)
        runCurrent()
        f.writes.receive()
        assertEquals(2, f.access.refreshCalls)
    }
}
