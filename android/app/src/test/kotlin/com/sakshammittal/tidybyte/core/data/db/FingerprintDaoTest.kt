package com.sakshammittal.tidybyte.core.data.db

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sakshammittal.tidybyte.core.media.api.DeckDecision
import com.sakshammittal.tidybyte.core.media.api.SwipeDecision
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class FingerprintDaoTest {
    private lateinit var db: TidyDatabase

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), TidyDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    }

    @After
    fun tearDown() = db.close()

    private fun fingerprint(key: String, size: Long) = AssetFingerprint(key, size, null, "$key.jpg", "image/jpeg")

    /** One row per key in every table that holds keys. */
    private suspend fun seed(key: String, size: Long, decision: DeckDecision) {
        db.fingerprints().upsert(listOf(fingerprint(key, size)))
        db.deck().upsertRecord(SwipeRecord(key, SwipeDecision.Kept, null, size))
        db.deck().record("allMedia", key, decision, "Pictures/Trips/", "DCIM/Camera/", "s1", size)
        db.compression().insert(
            CompressionRecord(
                originalKey = key, replacementKey = "$key-new", mediaType = CompressionMediaType.Video,
                originalSizeBytes = size, compressedSizeBytes = 1, preset = "1080p",
                outcome = CompressionOutcome.Completed, saveAttempted = true, deletesOriginal = true, compressedAt = size,
            ),
        )
    }

    @Test
    fun remapSwapsTwoKeysInEveryTable() = runTest {
        seed("v:1", size = 100, decision = DeckDecision.Album)
        seed("v:2", size = 200, decision = DeckDecision.Marked)

        db.fingerprints().remap(mapOf("v:1" to "v:2", "v:2" to "v:1"), dropped = emptyList())

        assertEquals(200L, db.fingerprints().get(listOf("v:1")).single().sizeBytes)
        assertEquals(100L, db.fingerprints().get(listOf("v:2")).single().sizeBytes)
        val decisions = db.deck().decisions("allMedia").associate { it.assetKey to it.decision }
        assertEquals(mapOf("v:1" to DeckDecision.Marked, "v:2" to DeckDecision.Album), decisions)
        assertEquals("v:2", db.moves().queued().single().assetKey)
        assertEquals(setOf("v:1", "v:2"), db.deck().swipedKeys().toSet())
        val history = db.compression().history().first().associate { it.originalSizeBytes to it.originalKey }
        assertEquals(mapOf(100L to "v:2", 200L to "v:1"), history)
    }

    @Test
    fun droppedKeysLeaveEveryTableButHistoryKeepsATombstone() = runTest {
        seed("v:1", size = 100, decision = DeckDecision.Album)
        seed("v:2", size = 200, decision = DeckDecision.Keep)

        db.fingerprints().remap(emptyMap(), dropped = listOf("v:1"))

        assertEquals(listOf("v:2"), db.fingerprints().all().map { it.assetKey })
        assertEquals(listOf("v:2"), db.deck().swipedKeys())
        assertEquals(listOf("v:2"), db.deck().decisions("allMedia").map { it.assetKey })
        assertEquals(emptyList<PendingMove>(), db.moves().queued())
        val history = db.compression().history().first().associate { it.originalSizeBytes to it.originalKey }
        assertEquals(mapOf(100L to "dropped:v:1", 200L to "v:2"), history)
    }

    @Test
    fun aCollisionThrowsAndChangesNothing() = runTest {
        seed("v:1", size = 100, decision = DeckDecision.Keep)
        seed("v:2", size = 200, decision = DeckDecision.Keep)

        val error = runCatching { db.fingerprints().remap(mapOf("v:1" to "v:2"), dropped = emptyList()) }.exceptionOrNull()

        assertNotNull(error)
        assertEquals(setOf("v:1", "v:2"), db.fingerprints().all().map { it.assetKey }.toSet())
        assertEquals(100L, db.fingerprints().get(listOf("v:1")).single().sizeBytes)
    }

    @Test
    fun getReadsMoreKeysThanOneQueryTakes() = runTest {
        val prints = (0 until 2_000).map { fingerprint("v:$it", it.toLong()) }
        db.fingerprints().upsert(prints)
        assertEquals(2_000, db.fingerprints().get(prints.map { it.assetKey }).size)
        db.fingerprints().delete(prints.map { it.assetKey })
        assertTrue(db.fingerprints().all().isEmpty())
    }
}
