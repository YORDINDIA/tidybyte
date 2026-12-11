package com.sakshammittal.tidybyte.core.work.snapshot

import com.sakshammittal.tidybyte.core.data.scan.SavedScanStore
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class WidgetSnapshotStoreTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test
    fun activeCollectorGetsDeletionSnapshotEvenWithSameTimestamp() = runTest {
        val store = WidgetSnapshotStore(SavedScanStore(tmp.root))
        val initial = WidgetSnapshot(10L, 40L, 100L, 2, 35L, 0, 0L, 35L, 0L, 0)
        store.save(initial)
        val snapshots = Channel<WidgetSnapshot?>(Channel.UNLIMITED)
        backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) {
            store.updates.collect { snapshots.send(it) }
        }
        assertEquals(initial, snapshots.receive())

        val afterDelete = initial.copy(screenshotCount = 1, screenshotBytes = 10L, reclaimableBytes = 10L)
        store.save(afterDelete)
        assertEquals(afterDelete, snapshots.receive())
        assertEquals(afterDelete, WidgetSnapshotStore(SavedScanStore(tmp.root)).load())
    }
}
