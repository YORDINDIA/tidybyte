package com.sakshammittal.tidybyte.core.work.snapshot

import android.Manifest
import android.app.usage.StorageStatsManager
import android.os.storage.StorageManager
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
import com.sakshammittal.tidybyte.app.TidyApplication
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

/** The worker runs the app's own writer: the container on Robolectric. The item figures are in [SnapshotWriterTest]. */
@RunWith(AndroidJUnit4::class)
class SnapshotWorkerTest {
    @get:Rule val tmp = TemporaryFolder()
    private val f by lazy { SnapshotFixture(tmp.root) }
    private val app = ApplicationProvider.getApplicationContext<TidyApplication>()
    private val storageStats = shadowOf(app.getSystemService(StorageStatsManager::class.java))

    @After
    fun tearDown() = f.close()

    private fun worker() = TestListenableWorkerBuilder<SnapshotWorker>(app).build()

    private fun grantFullAccess() =
        shadowOf(app).grantPermissions(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO)

    /** A second process start keeps the enqueued work; it never waits for a network (SAFE-12). */
    @Test
    fun theDailyWorkIsKeptAndNeedsOnlyABatteryThatIsNotLow() = runTest {
        WorkManagerTestInitHelper.initializeTestWorkManager(app, Configuration.Builder().setExecutor(SynchronousExecutor()).build())
        val workManager = WorkManager.getInstance(app)
        fun info() = workManager.getWorkInfosForUniqueWork(SnapshotScheduler.WORK_NAME).get().single()

        SnapshotScheduler(backgroundScope, f.media, f.writer, workManager).start()
        val first = info()
        SnapshotScheduler(backgroundScope, f.media, f.writer, workManager).start()

        val info = info()
        assertEquals(first.id, info.id)
        assertEquals(WorkInfo.State.ENQUEUED, info.state)
        assertTrue(info.constraints.requiresBatteryNotLow())
        assertEquals(NetworkType.NOT_REQUIRED, info.constraints.requiredNetworkType)
        assertFalse(info.constraints.requiresCharging())
        assertEquals(TimeUnit.HOURS.toMillis(24), info.periodicityInfo?.repeatIntervalMillis)
    }

    @Test
    fun theWorkerWritesTheSnapshotWithTheDeviceStorage() = runTest {
        grantFullAccess()
        storageStats.setStorageDeviceFreeAndTotalBytes(StorageManager.UUID_DEFAULT, 28_000_000_000, 128_000_000_000)

        assertEquals(Result.success(), worker().doWork())

        val snapshot = app.container.widgetSnapshots.load()!!
        assertEquals(100_000_000_000L to 128_000_000_000L, snapshot.usedBytes to snapshot.totalBytes)
        assertTrue(app.container.snapshotWriter.hasToday())
    }

    /** SAFE-17: with no media permission the worker writes nothing, and the run still counts as done. */
    @Test
    fun withoutFullAccessTheWorkerWritesNothing() = runTest {
        assertEquals(Result.success(), worker().doWork())
        assertNull(app.container.widgetSnapshots.load())
        assertFalse(app.container.snapshotWriter.hasToday())
    }

    @Test
    fun aFailedWriteRetries() = runTest {
        grantFullAccess()
        storageStats.removeStorageDevice(StorageManager.UUID_DEFAULT)

        assertEquals(Result.retry(), worker().doWork())
        assertFalse(app.container.snapshotWriter.hasToday())
    }
}
