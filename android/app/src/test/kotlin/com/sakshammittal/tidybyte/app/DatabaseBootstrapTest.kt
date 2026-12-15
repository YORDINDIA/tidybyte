package com.sakshammittal.tidybyte.app

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sakshammittal.tidybyte.core.data.db.TidyDatabase
import com.sakshammittal.tidybyte.fakes.mediaItem
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DatabaseBootstrapTest {
    private val context = ApplicationProvider.getApplicationContext<android.content.Context>()

    @Test
    fun diskDatabaseIsPreferred() {
        val bootstrap = DatabaseBootstrap(
            context,
            openMemory = { error("memory must not be opened") },
        )

        val state = bootstrap.open()

        assertTrue(state is DatabaseState.Disk)
        assertTrue(checkNotNull(bootstrap.database).isOpen)
        assertTrue(context.getDatabasePath("tidybyte.db").exists())
        assertEquals(true, state.allowsDurableWrites)
        bootstrap.database?.close()
    }

    @Test
    fun diskFailureFallsBackToMemory() {
        val bootstrap = DatabaseBootstrap(
            context,
            openDisk = { error("disk failure") },
            openMemory = { TidyDatabase.buildInMemory(context) },
        )

        val state = bootstrap.open()

        assertTrue(state is DatabaseState.Memory)
        assertTrue(checkNotNull(bootstrap.database).isOpen)
        assertEquals(false, state.allowsDurableWrites)
        bootstrap.database?.close()
    }

    @Test
    fun bothDatabaseOptionsFailWithoutThrowing() {
        val bootstrap = DatabaseBootstrap(
            context,
            openDisk = { error("disk failure") },
            openMemory = { error("memory failure") },
        )

        val state = bootstrap.open()

        assertTrue(state is DatabaseState.Unavailable)
        val unavailable = state as DatabaseState.Unavailable
        assertEquals("disk failure", unavailable.diskError.message)
        assertEquals("memory failure", unavailable.memoryError.message)
        assertEquals(false, state.allowsDurableWrites)
    }

    @Test
    fun retryAfterBothFailuresOpensOnceAndKeepsExistingDaosUsable() {
        var attempts = 0
        val bootstrap = DatabaseBootstrap(
            context,
            openDisk = {
                if (++attempts == 1) error("disk failure")
                TidyDatabase.build(context)
            },
            openMemory = { error("memory failure") },
        )
        assertTrue(bootstrap.open() is DatabaseState.Unavailable)
        assertNull(bootstrap.database)
        assertEquals(DatabaseState.Disk, bootstrap.open())
        val opened = checkNotNull(bootstrap.database)
        try {
            assertEquals(DatabaseState.Disk, bootstrap.open())
            assertSame(opened, bootstrap.database)
            assertEquals(2, attempts)
            assertTrue(opened.isOpen)
        } finally {
            opened.close()
        }
    }

    @Test
    fun memoryModeRejectsEveryRequestForMediaChangesBeforeConsent() = runTest {
        val item = mediaItem(1)
        val selected = listOf(item)
        with(DatabaseReadOnlyMediaMutations) {
            val results = listOf(
                trash(selected), restore(selected), applyPendingMoves(null), reverseMoves(listOf(item.key)),
                setFavorite(selected, true), requestWrite(selected),
            )
            results.forEach {
                assertTrue(it.affected.isEmpty())
                assertTrue(it.error is DatabaseReadOnlyException)
                assertFalse(it.declined)
            }
        }
    }
}
