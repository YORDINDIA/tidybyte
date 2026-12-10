package com.sakshammittal.tidybyte.core.work.snapshot

import com.sakshammittal.tidybyte.core.data.scan.SavedScanStore
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** AND-44: the widget reads only the last snapshot. A second save replaces the first, and nothing is read before one exists. */
class WidgetSnapshotTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private fun store() = WidgetSnapshotStore(SavedScanStore(File(tmp.root, "widget")))

    private fun snapshot(capturedAt: Long, usedBytes: Long) = WidgetSnapshot(
        capturedAt = capturedAt,
        usedBytes = usedBytes,
        totalBytes = 128_000_000_000L,
        screenshotCount = 12,
        screenshotBytes = 2_000_000_000L,
        largeFileCount = 3,
        largeFileBytes = 1_500_000_000L,
        reclaimableBytes = 3_500_000_000L,
        lifetimeFreedBytes = 9_000_000_000L,
        lifetimeItemCount = 40,
    )

    @Test
    fun loadIsNullBeforeTheFirstSnapshot() = runBlocking {
        assertNull(store().load())
    }

    @Test
    fun aSavedSnapshotLoadsBackWithEveryField() = runBlocking {
        val saved = snapshot(capturedAt = 1_000L, usedBytes = 80_000_000_000L)
        store().save(saved)
        assertEquals(saved, store().load())
    }

    @Test
    fun aSecondSaveReplacesTheFirst() = runBlocking {
        val widget = store()
        widget.save(snapshot(capturedAt = 1_000L, usedBytes = 80_000_000_000L))
        val latest = snapshot(capturedAt = 2_000L, usedBytes = 90_000_000_000L)
        widget.save(latest)
        assertEquals(latest, widget.load())
    }
}
