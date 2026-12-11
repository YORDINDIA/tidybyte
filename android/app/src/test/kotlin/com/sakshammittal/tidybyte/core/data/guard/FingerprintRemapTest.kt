package com.sakshammittal.tidybyte.core.data.guard

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sakshammittal.tidybyte.core.data.db.AssetFingerprint
import com.sakshammittal.tidybyte.core.data.db.FingerprintDao
import com.sakshammittal.tidybyte.core.data.db.SwipeRecord
import com.sakshammittal.tidybyte.core.data.db.TidyDatabase
import com.sakshammittal.tidybyte.core.media.api.DeckDecision
import com.sakshammittal.tidybyte.core.media.api.MediaAccess
import com.sakshammittal.tidybyte.core.media.api.MediaItem
import com.sakshammittal.tidybyte.core.media.api.RemapResult
import com.sakshammittal.tidybyte.core.media.api.SwipeDecision
import com.sakshammittal.tidybyte.fakes.FakeAccessRepository
import com.sakshammittal.tidybyte.fakes.FakeMediaRepository
import com.sakshammittal.tidybyte.fakes.mediaItem
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class FingerprintRemapTest {
    private lateinit var db: TidyDatabase
    private val media = FakeMediaRepository()
    private val access = FakeAccessRepository()
    private lateinit var guard: FingerprintAssetKeyGuard

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), TidyDatabase::class.java).build()
        guard = FingerprintAssetKeyGuard(db.fingerprints(), media, access)
    }

    @After
    fun tearDown() = db.close()

    /** Stores [items] the way a swipe does: a fingerprint row plus a delete mark. */
    private suspend fun store(vararg items: MediaItem) = items.forEach {
        db.deck().record("allMedia", AssetFingerprint.of(it), DeckDecision.Marked, null, it.relativePath, "s1", 1)
    }

    /** The same file as [item] after a MediaStore rebuild gave it the `_ID` [newId]. */
    private fun moved(item: MediaItem, newId: Long) = item.copy(id = newId)

    private suspend fun storedKeys() = db.fingerprints().all().map { it.assetKey }.toSet()

    private suspend fun markedKeys() = db.deck().markedKeys("allMedia").toSet()

    /** SAFE-07, SAFE-14: a key whose size, date taken, name or type changed does not verify, so it is not sent. */
    @Test
    fun verifyMatchesOnlyAnIdenticalStoredRow() = runTest {
        val photo = mediaItem(1, dateTakenMs = null)
        val others = listOf(mediaItem(2), mediaItem(3), mediaItem(4), mediaItem(5))
        store(photo, *others.toTypedArray())

        val current = listOf(
            photo,
            others[0].copy(sizeBytes = 7),
            others[1].copy(dateTakenMs = null),
            others[2].copy(displayName = "IMG_other.jpg"),
            others[3].copy(mimeType = "image/png"),
            mediaItem(6),
        )
        assertEquals(setOf(photo.key), guard.verify(current))
    }

    @Test
    fun unchangedKeysKept() = runTest {
        val items = listOf(mediaItem(1), mediaItem(2))
        store(*items.toTypedArray())
        media.library = items

        assertEquals(RemapResult(remapped = 0, dropped = 0), guard.onVersionChanged())
        assertEquals(items.map { it.key }.toSet(), storedKeys())
        assertEquals(items.map { it.key }.toSet(), markedKeys())
    }

    @Test
    fun movedIdRemapped() = runTest {
        val photo = mediaItem(1)
        store(photo, mediaItem(2))
        // _ID 1 now names another file; the photo is _ID 50.
        media.library = listOf(mediaItem(1, displayName = "IMG_new.jpg"), moved(photo, 50), mediaItem(2))

        assertEquals(RemapResult(remapped = 1, dropped = 0), guard.onVersionChanged())
        assertEquals(setOf("external_primary:50", "external_primary:2"), markedKeys())
        assertEquals(setOf("external_primary:50", "external_primary:2"), guard.verify(media.library))
    }

    @Test
    fun deletedDropped() = runTest {
        store(mediaItem(1), mediaItem(2))
        db.deck().upsertRecord(SwipeRecord("external_primary:1", SwipeDecision.Kept, null, 1))
        media.library = listOf(mediaItem(2))

        assertEquals(RemapResult(remapped = 0, dropped = 1), guard.onVersionChanged())
        assertEquals(setOf("external_primary:2"), storedKeys())
        assertEquals(setOf("external_primary:2"), markedKeys())
        assertEquals(emptyList<String>(), db.deck().swipedKeys())
    }

    @Test
    fun ambiguousDropped() = runTest {
        val photo = mediaItem(1)
        val twinA = mediaItem(2, displayName = "IMG_twin.jpg")
        val twinB = mediaItem(3, displayName = "IMG_twin.jpg", dateTakenMs = 2_000)
        store(photo, twinA, twinB)
        // Two current files carry the photo's fingerprint; one current file carries the twins' fingerprint.
        media.library = listOf(moved(photo, 10), moved(photo, 11), moved(twinA, 12))

        assertEquals(RemapResult(remapped = 0, dropped = 3), guard.onVersionChanged())
        assertEquals(emptySet<String>(), storedKeys())
    }

    @Test
    fun aMovedKeyThatClaimsAKeptKeyIsDropped() = runTest {
        val twin = mediaItem(1, displayName = "IMG_twin.jpg")
        val stale = mediaItem(2, displayName = "IMG_twin.jpg", dateTakenMs = 1_000)
        store(twin, stale)
        media.library = listOf(twin)

        assertEquals(RemapResult(remapped = 0, dropped = 1), guard.onVersionChanged())
        assertEquals(setOf(twin.key), storedKeys())
    }

    @Test
    fun swapAtoB() = runTest {
        val a = mediaItem(1)
        val b = mediaItem(2)
        store(a)
        db.deck().record("allMedia", AssetFingerprint.of(b), DeckDecision.Keep, null, b.relativePath, "s1", 1)
        media.library = listOf(moved(a, 2), moved(b, 1))

        assertEquals(RemapResult(remapped = 2, dropped = 0), guard.onVersionChanged())
        assertEquals(setOf("external_primary:2"), markedKeys())
        assertEquals(setOf("external_primary:1", "external_primary:2"), guard.verify(media.library))
    }

    /** SAFE-17: under partial access an unseen key is not a deleted key, so marks for unseen keys are kept. */
    @Test
    fun partialAccessKeepsUnseenKeys() = runTest {
        store(mediaItem(1), mediaItem(2))
        media.library = listOf(mediaItem(2))
        for (state in listOf(MediaAccess.Partial, MediaAccess.None)) {
            access.current.value = access.current.value.copy(media = state)
            assertEquals(RemapResult(remapped = 0, dropped = 0, skipped = true), guard.onVersionChanged())
        }
        assertEquals(setOf("external_primary:1", "external_primary:2"), markedKeys())
    }

    /** The change source keeps the old version when the re-map is skipped, so the next check re-maps. */
    @Test
    fun anEmptyLibraryChangesNothing() = runTest {
        store(mediaItem(1))
        assertEquals(RemapResult(remapped = 0, dropped = 0, skipped = true), guard.onVersionChanged())
        assertEquals(setOf("external_primary:1"), markedKeys())
    }

    /**
     * The MediaProvider reset of SP4: all 25,000 stored keys move, each onto another stored key's old `_ID`. Timed
     * on an in-memory DAO that runs the real `remap`: Room under Robolectric takes 1.1-1.5 s here when the machine
     * is idle and 4-5 s when other builds run, so it measures the host, not the re-map. Device timing is SP4.
     */
    @Test
    fun twentyFiveThousandMovedKeysUnderTwoSeconds() = runTest {
        val n = 25_000
        val stored = (1..n).map { mediaItem(it.toLong(), sizeBytes = 1_000L + it) }
        val dao = InMemoryFingerprintDao(stored.map(AssetFingerprint::of))
        media.library = stored.map { moved(it, n + 1 - it.id) }

        val start = System.nanoTime()
        val result = FingerprintAssetKeyGuard(dao, media, access).onVersionChanged()
        val elapsedMs = (System.nanoTime() - start) / 1_000_000

        assertEquals(RemapResult(remapped = n, dropped = 0), result)
        assertEquals(media.library.map(AssetFingerprint::of).toSet(), dao.rows.values.toSet())
        assertTrue("re-map took $elapsedMs ms", elapsedMs < 2_000)
    }

    /** Only the fingerprint table, in a map; every other table of `remap` is empty. */
    private class InMemoryFingerprintDao(rows: List<AssetFingerprint>) : FingerprintDao() {
        val rows = rows.associateByTo(HashMap()) { it.assetKey }

        override suspend fun upsert(fingerprints: List<AssetFingerprint>) = fingerprints.forEach { rows[it.assetKey] = it }

        override suspend fun all() = rows.values.toList()

        override suspend fun getChunk(keys: List<String>) = keys.mapNotNull { rows[it] }

        override suspend fun deleteChunk(keys: List<String>) {
            rows.keys.removeAll(keys.toSet())
        }

        override suspend fun rekeyFingerprint(from: String, to: String) {
            rows.remove(from)?.let { rows[to] = it.copy(assetKey = to) }
        }

        override suspend fun deleteRecords(keys: List<String>) = Unit
        override suspend fun deleteEntries(keys: List<String>) = Unit
        override suspend fun deleteMoves(keys: List<String>) = Unit
        override suspend fun rekeyRecord(from: String, to: String) = Unit
        override suspend fun rekeyEntry(from: String, to: String) = Unit
        override suspend fun rekeyMove(from: String, to: String) = Unit
        override suspend fun rekeyOriginal(from: String, to: String) = Unit
        override suspend fun rekeyReplacement(from: String, to: String) = Unit
    }
}
