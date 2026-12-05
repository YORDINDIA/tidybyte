package com.sakshammittal.tidybyte.core.work.compression

import android.provider.MediaStore.MediaColumns
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sakshammittal.tidybyte.core.data.db.CompressionOutcome
import com.sakshammittal.tidybyte.core.data.db.CompressionOutcome.Completed
import com.sakshammittal.tidybyte.core.data.db.CompressionOutcome.Failed
import com.sakshammittal.tidybyte.core.data.db.CompressionOutcome.Kept
import com.sakshammittal.tidybyte.core.data.db.CompressionOutcome.Pending
import com.sakshammittal.tidybyte.core.media.api.MediaItem
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.GraphicsMode

/**
 * SAFE-11: the process dies after each step of the swap ([Kill]); the next launch only reconciles. The outcome table
 * of PRD §3.3 "Reconcile": both versions present is Kept, only the copy is Completed, no copy is Failed. Reconcile
 * never trashes or deletes: no consent call, no deleted row, every original as the crash left it.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CompressionCrashTest {
    private val f = CompressionFixture()

    @After
    fun tearDown() = f.close()

    /** Starts a batch for [items], waits for the [Kill], reconciles in a new "process", and returns the outcomes. */
    private fun crash(items: List<MediaItem>, encoder: FakeEncoder = FakeEncoder(), replace: Boolean = true): List<CompressionOutcome> = runBlocking {
        val runner = f.runner()
        runner.start(items, encoder, replace)
        f.awaitDeath()
        f.settle(runner)
        val pendingAtDeath = f.rows().count { it.outcome == Pending }
        val calls = f.mutations.calls.size
        val trashed = items.associate { it.key to f.trashed(it.key) }

        f.runner().reconcile()

        assertEquals("Reconcile asks for no consent", calls, f.mutations.calls.size)
        assertEquals("Reconcile deletes no row", emptyList<String>(), f.store.deleted)
        assertEquals("Reconcile leaves every original as it was", trashed, items.associate { it.key to f.trashed(it.key) })
        assertFalse("Something was left Pending", f.rows().any { it.outcome == Pending })
        assert(pendingAtDeath > 0)
        f.rows().map { it.outcome }
    }

    private fun one() = runBlocking { f.seed(f.photo(1)) }

    private fun assertOriginalsPresent(items: List<MediaItem>) = items.forEach { assertEquals(it.key, 0, f.trashed(it.key)) }

    @Test
    fun afterBeginPending() {
        val items = one()
        assertEquals(listOf(Failed), crash(items, FakeEncoder(onEncode = { throw Kill() })))
        assertOriginalsPresent(items)
    }

    @Test
    fun afterSaveAttempted() {
        val items = one()
        f.store.onWrite = { if (it == "insert") throw Kill() }
        assertEquals(listOf(Failed), crash(items))
        assertEquals(true, runBlocking { f.rows().single().saveAttempted })
        assertOriginalsPresent(items)
    }

    @Test
    fun afterTheInsertTheHalfWrittenCopyStaysHidden() {
        val items = one()
        f.store.onWrite = { if (it == "inserted") throw Kill() }
        assertEquals(listOf(Failed), crash(items))
        val orphan = (f.store.files.keys - items.map { it.key }.toSet()).single()
        assertEquals("Still pending: never shown, MediaStore expires it", 1, f.store.flag(orphan, MediaColumns.IS_PENDING))
        assertOriginalsPresent(items)
    }

    @Test
    fun afterRecordReplacementTheNextItemDies() {
        // The device scenario: copies 1 and 2 saved, the process dies at copy 3.
        val items = runBlocking { f.seed(f.photo(1, 3_000_000), f.photo(2, 2_000_000), f.photo(3, 1_000_000)) }
        val encoder = FakeEncoder(onEncode = { if (it.id == 3L) throw Kill() })
        assertEquals(listOf(Kept, Kept, Failed), crash(items, encoder))
        assertOriginalsPresent(items)
    }

    @Test
    fun afterFinalizeTheRowStaysAsItWas() {
        val items = runBlocking { f.seed(f.photo(1, 2_000_000), f.photo(2, 1_000_000)) }
        val encoder = FakeEncoder(onEncode = { if (it.id == 2L) throw Kill() })
        assertEquals(listOf(Kept, Failed), crash(items, encoder, replace = false))
        assertOriginalsPresent(items)
    }

    @Test
    fun whileTheTrashConsentIsUp() {
        val items = runBlocking { f.seed(f.photo(1), f.photo(2)) }
        f.mutations.affected = { throw Kill() }
        assertEquals(listOf(Kept, Kept), crash(items))
        assertOriginalsPresent(items)
    }

    @Test
    fun afterTheTrashWasConfirmed() {
        val items = runBlocking { f.seed(f.photo(1), f.photo(2)) }
        f.mutations.affected = { keys ->
            f.store.set(keys, MediaColumns.IS_TRASHED, 1)
            throw Kill()
        }
        assertEquals(listOf(Completed, Completed), crash(items))
        // Trashed by the user's consent before the crash, not by reconcile.
        items.forEach { assertEquals(1, f.trashed(it.key)) }
    }
}
