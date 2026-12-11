package com.sakshammittal.tidybyte.core.data.db

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sakshammittal.tidybyte.core.media.api.DeckDecision
import com.sakshammittal.tidybyte.core.media.api.DeckDecision.Album
import com.sakshammittal.tidybyte.core.media.api.DeckDecision.Keep
import com.sakshammittal.tidybyte.core.media.api.DeckDecision.Marked
import com.sakshammittal.tidybyte.core.media.api.DeckDecision.Skip
import com.sakshammittal.tidybyte.core.media.api.SwipeDecision
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DeckDaoTest {
    private lateinit var db: TidyDatabase
    private val deck get() = db.deck()
    private val moves get() = db.moves()

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), TidyDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    }

    @After
    fun tearDown() = db.close()

    private suspend fun record(
        deckKey: String?,
        key: String,
        decision: DeckDecision,
        albumPath: String? = null,
        now: Long = 1,
        sizeBytes: Long = 1_000,
        sessionId: String = "s1",
    ) = deck.record(
        deckKey, AssetFingerprint(key, sizeBytes, null, "$key.jpg", "image/jpeg"), decision, albumPath,
        fromRelativePath = "DCIM/Camera/", sessionId = sessionId, now = now,
    )

    private suspend fun decisionsOf(deckKey: String) = deck.decisions(deckKey).associate { it.assetKey to it.decision }

    @Test
    fun aNewDecisionReplacesTheDecksRow() = runTest {
        record("allMedia", "k1", Keep, now = 1)
        record("allMedia", "k1", Skip, now = 2)
        assertEquals(listOf(SwipeDeckEntry("allMedia", "k1", Skip, 2)), deck.decisions("allMedia"))
    }

    @Test
    fun anyDecisionButMarkedClearsTheKeysMarksInEveryDeck() = runTest {
        record("allMedia", "k1", Marked)
        record("screenshots", "k1", Marked)
        record("screenshots", "k2", Marked)
        record("notSwipedYet", "k1", Keep)
        assertEquals(emptyList<String>(), deck.markedKeys("allMedia"))
        assertEquals(listOf("k2"), deck.markedKeys("screenshots"))
        assertEquals(mapOf("k1" to Keep), decisionsOf("notSwipedYet"))
    }

    @Test
    fun aMarkKeepsOtherDecksMarks() = runTest {
        record("allMedia", "k1", Marked)
        record("screenshots", "k1", Marked)
        assertEquals(2, deck.allMarked().first().size)
    }

    @Test
    fun albumQueuesAMoveUnlessTheFileIsAlreadyThere() = runTest {
        record("allMedia", "k1", Album, albumPath = "Pictures/Trips/", now = 5)
        assertEquals(
            PendingMove("k1", "allMedia", "s1", "DCIM/Camera/", "Pictures/Trips/", MoveState.Queued, 5, null),
            moves.get("k1"),
        )
        record("allMedia", "k1", Album, albumPath = "dcim/camera/")
        assertNull(moves.get("k1"))
        assertEquals(mapOf("k1" to Album), decisionsOf("allMedia"))
    }

    @Test
    fun anotherDecisionDropsTheQueuedMoveButNotAnAppliedOne() = runTest {
        record("allMedia", "k1", Album, albumPath = "Pictures/Trips/")
        record("allMedia", "k1", Keep)
        assertNull(moves.get("k1"))

        record("allMedia", "k2", Album, albumPath = "Pictures/Trips/")
        moves.markApplied("k2", at = 9)
        record("allMedia", "k2", Skip)
        assertEquals(MoveState.Applied, moves.get("k2")?.state)
    }

    @Test
    fun aMarkOrMotionDecisionInAnotherDeckKeepsTheQueuedMove() = runTest {
        record("allMedia", "k1", Album, albumPath = "Pictures/Pets/")
        record("motionPhotos", "k1", DeckDecision.KeepMotion)
        record("motionPhotos", "k1", DeckDecision.Convert)
        record("screenshots", "k1", Marked)
        record(null, "k1", Marked, sessionId = "s2")
        assertEquals(MoveState.Queued, moves.get("k1")?.state)
    }

    @Test
    fun aMarkInTheSameDeckOrSessionDropsTheQueuedMove() = runTest {
        record("allMedia", "k1", Album, albumPath = "Pictures/Pets/")
        record("allMedia", "k1", Marked)
        assertNull(moves.get("k1"))

        record(null, "k2", Album, albumPath = "Pictures/Pets/")
        record(null, "k2", Marked)
        assertNull(moves.get("k2"))
    }

    @Test
    fun aLaterKeepDropsAFailedMove() = runTest {
        record("allMedia", "k1", Album, albumPath = "Pictures/Pets/")
        moves.markFailed("k1")
        record("screenshots", "k1", Keep)
        assertNull(moves.get("k1"))

        record("allMedia", "k2", Album, albumPath = "Pictures/Pets/")
        moves.markFailed("k2")
        record("allMedia", "k2", Marked)
        assertNull(moves.get("k2"))
    }

    @Test
    fun anUnsavedSessionWritesNoDeckRowAndClearsNoMark() = runTest {
        record("allMedia", "k1", Marked)
        record(null, "k1", Album, albumPath = "Pictures/Trips/")
        record(null, "k2", Keep)
        assertEquals(mapOf("k1" to Marked), decisionsOf("allMedia"))
        assertEquals(null, moves.get("k1")?.deckKey)
        assertEquals(MoveState.Queued, moves.get("k1")?.state)
    }

    @Test
    fun everyDeckAndMoveKeyHasAFingerprint() = runTest {
        record("allMedia", "k1", Marked)
        record("screenshots", "k2", Keep)
        record(null, "k3", Album, albumPath = "Pictures/Trips/")
        record("allMedia", "k4", Album, albumPath = "Pictures/Trips/")
        record("allMedia", "k1", Marked, sizeBytes = 2_000)

        val keys = (deck.decisions("allMedia") + deck.decisions("screenshots")).map { it.assetKey } +
            moves.queued().map { it.assetKey }
        val prints = db.fingerprints().get(keys).associateBy { it.assetKey }
        assertEquals(setOf("k1", "k2", "k3", "k4"), keys.toSet())
        assertEquals(keys.toSet(), prints.keys)
        assertEquals(2_000L, prints.getValue("k1").sizeBytes)
    }

    @Test
    fun albumNeedsAPath() = runTest {
        val error = runCatching { record("allMedia", "k1", Album) }.exceptionOrNull()
        assertTrue(error is IllegalArgumentException)
        assertEquals(emptyList<SwipeDeckEntry>(), deck.decisions("allMedia"))
    }

    @Test
    fun removeEverywhereDropsEntriesAndMovesInChunks() = runTest {
        val keys = (0 until 2_000).map { "k$it" }
        keys.forEach { record("allMedia", it, Album, albumPath = "Pictures/Trips/") }
        record("screenshots", "k1", Marked)
        record("screenshots", "keep", Skip)
        deck.removeEverywhere(keys)
        assertEquals(emptyList<SwipeDeckEntry>(), deck.decisions("allMedia"))
        assertEquals(mapOf("keep" to Skip), decisionsOf("screenshots"))
        assertEquals(0, moves.queuedCount().first())
    }

    @Test
    fun removeAndRemoveKindsActOnOneDeck() = runTest {
        record("allMedia", "k1", Keep)
        record("allMedia", "k2", Marked)
        record("allMedia", "k3", Album, albumPath = "Pictures/Trips/")
        record("screenshots", "k1", Skip)
        deck.remove(listOf("k1"), "allMedia")
        assertEquals(mapOf("k2" to Marked, "k3" to Album), decisionsOf("allMedia"))
        assertEquals(mapOf("k1" to Skip), decisionsOf("screenshots"))

        deck.removeKinds(listOf(Keep, Skip, Album), "allMedia")
        assertEquals(mapOf("k2" to Marked), decisionsOf("allMedia"))
        deck.removeKinds(listOf(Marked), "allMedia")
        assertEquals(emptyMap<String, DeckDecision>(), decisionsOf("allMedia"))
    }

    @Test
    fun decisionsAreOldestFirst() = runTest {
        record("allMedia", "late", Keep, now = 30)
        record("allMedia", "early", Keep, now = 10)
        assertEquals(listOf("early", "late"), deck.decisions("allMedia").map { it.assetKey })
    }

    @Test
    fun swipeRecordsUpsertPerAsset() = runTest {
        deck.upsertRecord(SwipeRecord("k1", SwipeDecision.Kept, null, 1))
        deck.upsertRecord(SwipeRecord("k1", SwipeDecision.AddedToAlbum, "Pictures/Trips/", 2))
        deck.upsertRecord(SwipeRecord("k2", SwipeDecision.Skipped, null, 3))
        assertEquals(setOf("k1", "k2"), deck.swipedKeys().toSet())
        deck.deleteRecords(listOf("k1"))
        assertEquals(listOf("k2"), deck.swipedKeys())
    }
}
