package com.sakshammittal.tidybyte.core.data.db

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MoveDaoTest {
    private lateinit var db: TidyDatabase
    private val moves get() = db.moves()

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), TidyDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    }

    @After
    fun tearDown() = db.close()

    private fun move(key: String, session: String = "s1", deckKey: String? = "allMedia", createdAt: Long = 1) =
        PendingMove(key, deckKey, session, "DCIM/Camera/", "Pictures/Trips/", MoveState.Queued, createdAt, null)

    @Test
    fun queuedRowsComeOldestFirstAndBySession() = runTest {
        moves.upsert(move("b", createdAt = 2))
        moves.upsert(move("a", createdAt = 1))
        moves.upsert(move("c", session = "s2", deckKey = null, createdAt = 3))
        assertEquals(listOf("a", "b", "c"), moves.queued().map { it.assetKey })
        assertEquals(listOf("c"), moves.queuedInSession("s2").map { it.assetKey })
        assertEquals(3, moves.queuedCount().first())
        assertEquals(2, moves.queuedCountInDeck("allMedia"))
    }

    @Test
    fun appliedAndFailedLeaveTheQueue() = runTest {
        moves.upsert(move("a"))
        moves.upsert(move("b"))
        moves.markApplied("a", at = 7)
        moves.markFailed("b")
        assertEquals(MoveState.Applied, moves.get("a")?.state)
        assertEquals(7L, moves.get("a")?.appliedAt)
        assertEquals(listOf("b"), moves.failed().map { it.assetKey })
        assertEquals(0, moves.queuedCount().first())

        moves.requeueFailed()
        assertEquals(listOf("b"), moves.queued().map { it.assetKey })
        assertEquals(emptyList<PendingMove>(), moves.failed())
    }

    @Test
    fun deleteQueuedKeepsAppliedRows() = runTest {
        moves.upsert(move("a"))
        moves.upsert(move("b"))
        moves.markApplied("b", at = 7)
        moves.deleteQueued("a")
        moves.deleteQueued("b")
        assertNull(moves.get("a"))
        assertEquals(MoveState.Applied, moves.get("b")?.state)

        moves.upsert(move("c"))
        moves.deleteAllQueued()
        assertNull(moves.get("c"))
        assertEquals(MoveState.Applied, moves.get("b")?.state)
    }

    @Test
    fun upsertReplacesTheAssetsRow() = runTest {
        moves.upsert(move("a"))
        moves.upsert(move("a").copy(toRelativePath = "Pictures/Pets/"))
        assertEquals(listOf("Pictures/Pets/"), moves.queued().map { it.toRelativePath })
    }
}
