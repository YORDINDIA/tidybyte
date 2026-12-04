package com.sakshammittal.tidybyte.core.work.snapshot

import android.content.Context
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.Configuration
import androidx.work.ListenableWorker.Result
import androidx.work.NetworkType
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.testing.WorkManagerTestInitHelper
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SnapshotWorkerTest {
    @get:Rule val tmp = TemporaryFolder()
    private val f by lazy { SnapshotFixture(tmp.root) }
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val owner = object : LifecycleOwner {
        override val lifecycle: Lifecycle = LifecycleRegistry(this)
    }

    @After
    fun tearDown() {
        SnapshotWorker.writer = null
        f.close()
    }

    private fun worker() = TestListenableWorkerBuilder<SnapshotWorker>(context).build()

    /** A second process start keeps the enqueued work; it never waits for a network (SAFE-12). */
    @Test
    fun theDailyWorkIsKeptAndNeedsOnlyABatteryThatIsNotLow() = runTest {
        WorkManagerTestInitHelper.initializeTestWorkManager(context, Configuration.Builder().setExecutor(SynchronousExecutor()).build())
        val workManager = WorkManager.getInstance(context)
        fun info() = workManager.getWorkInfosForUniqueWork(SnapshotScheduler.WORK_NAME).get().single()

        SnapshotScheduler(backgroundScope, f.media, f.writer, workManager).start(owner.lifecycle)
        val first = info()
        SnapshotScheduler(backgroundScope, f.media, f.writer, workManager).start(owner.lifecycle)

        val info = info()
        assertEquals(first.id, info.id)
        assertEquals(WorkInfo.State.ENQUEUED, info.state)
        assertTrue(info.constraints.requiresBatteryNotLow())
        assertEquals(NetworkType.NOT_REQUIRED, info.constraints.requiredNetworkType)
        assertFalse(info.constraints.requiresCharging())
        assertEquals(TimeUnit.HOURS.toMillis(24), info.periodicityInfo?.repeatIntervalMillis)
    }

    @Test
    fun theWorkerWritesTheSnapshot() = runTest {
        SnapshotWorker.writer = f.writer

        assertEquals(Result.success(), worker().doWork())
        assertTrue(f.writer.hasToday())
    }

    @Test
    fun withNoWriterOrAFailedWriteTheWorkerRetries() = runTest {
        assertEquals(Result.retry(), worker().doWork())

        SnapshotWorker.writer = f.writer
        f.deviceError = IOException("volume gone")
        assertEquals(Result.retry(), worker().doWork())
        assertFalse(f.writer.hasToday())
    }
}
