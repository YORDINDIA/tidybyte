package com.sakshammittal.tidybyte.core.media.move

import androidx.room.Room
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sakshammittal.tidybyte.app.MainActivity
import com.sakshammittal.tidybyte.core.data.db.AssetFingerprint
import com.sakshammittal.tidybyte.core.data.db.TidyDatabase
import com.sakshammittal.tidybyte.core.data.guard.FingerprintAssetKeyGuard
import com.sakshammittal.tidybyte.core.media.NoLibraryChanges
import com.sakshammittal.tidybyte.core.media.access.AndroidAccessRepository
import com.sakshammittal.tidybyte.core.media.api.DeckDecision
import com.sakshammittal.tidybyte.core.media.api.MediaAccess
import com.sakshammittal.tidybyte.core.media.api.MediaQueries
import com.sakshammittal.tidybyte.core.media.mutation.MediaStoreMutations
import com.sakshammittal.tidybyte.core.media.store.MediaStoreRepository
import com.sakshammittal.tidybyte.spike.Answer
import com.sakshammittal.tidybyte.spike.Consent
import com.sakshammittal.tidybyte.spike.Spike
import com.sakshammittal.tidybyte.testing.markOnboarded
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * SAFE-14, SP3 on a device: the real engine moves 3 seeded items to `Pictures/TBSeedMoved/` with one write request
 * (Allow is pressed with the `docs/SPIKES.md` selectors, or no dialog shows with MANAGE_MEDIA), then reverses them.
 * The JVM tests stand in for the `RELATIVE_PATH` update; this is the only test of the real one.
 */
@RunWith(AndroidJUnit4::class)
class MoveRoundTripDeviceTest {

    /** SAFE-14. Simulate a reused MediaStore ID by queuing an older size for a real fixture. */
    @Test
    fun changedPhotoIsDroppedBeforeTheWriteRequest() = runBlocking {
        Spike.grantMediaRead()
        val db = Room.inMemoryDatabaseBuilder(Spike.ctx, TidyDatabase::class.java).build()
        try {
            val access = AndroidAccessRepository(Spike.ctx)
            assumeTrue("needs full read access", access.state.value.media == MediaAccess.Full)
            val media = MediaStoreRepository(Spike.ctx, db.moves(), NoLibraryChanges)
            val items = media.query(MediaQueries.album("Pictures/TBSeed/Bulk/"))
            assumeTrue("seed.py bulk set missing", items.isNotEmpty())
            val item = items.first()
            val stale = AssetFingerprint.of(item).copy(sizeBytes = item.sizeBytes + 1)
            db.deck().record(null, stale, DeckDecision.Album, "Pictures/TBSeedMoved/", item.relativePath, "changed", 1)
            val engine = MediaStoreMutations(
                Spike.ctx, access, { error("A changed file must never reach consent") }, db.moves(),
                FingerprintAssetKeyGuard(db.fingerprints(), media, access), media,
            )

            val result = engine.applyPendingMoves("changed")

            assertNull(result.error)
            assertTrue(result.requested.isEmpty())
            assertTrue(result.affected.isEmpty())
            assertEquals(setOf(item.key), result.dropped)
            assertNull(db.moves().get(item.key))
            assertEquals(item.relativePath, media.items(setOf(item.key)).getValue(item.key).relativePath)
        } finally {
            db.close()
        }
    }

    @Test
    fun move3ThenReverse3() = runBlocking {
        Spike.grantMediaRead()
        val db = Room.inMemoryDatabaseBuilder(Spike.ctx, TidyDatabase::class.java).build()
        val access = AndroidAccessRepository(Spike.ctx)
        assumeTrue("needs full read access", access.state.value.media == MediaAccess.Full)
        val media = MediaStoreRepository(Spike.ctx, db.moves(), NoLibraryChanges)
        val items = media.query(MediaQueries.album("Pictures/TBSeed/Bulk/")).take(3)
        assumeTrue("seed.py bulk set missing", items.size == 3)
        val target = "Pictures/TBSeedMoved/"
        items.forEach {
            db.deck().record(null, AssetFingerprint.of(it), DeckDecision.Album, target, it.relativePath, "device", 1)
        }

        markOnboarded()
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            val consent = Consent(scenario)
            var step = 0
            val engine = MediaStoreMutations(
                Spike.ctx,
                access,
                { consent.run(it, "w2a-move-${step++}", Answer.Allow).ok },
                db.moves(),
                FingerprintAssetKeyGuard(db.fingerprints(), media, access),
                media,
            )
            val keys = items.map { it.key }.toSet()
            val moved = engine.applyPendingMoves()
            try {
                Spike.log("W2A move affected=${moved.affected.size} declined=${moved.declined}")
                assertEquals(keys, moved.affected)
                assertEquals(setOf(target), media.items(keys).values.map { it.relativePath }.toSet())
            } finally {
                val back = engine.reverseMoves(keys)
                Spike.log("W2A reverse affected=${back.affected.size} declined=${back.declined}")
                assertEquals(moved.affected, back.affected)
                assertEquals(setOf("Pictures/TBSeed/Bulk/"), media.items(keys).values.map { it.relativePath }.toSet())
                db.close()
            }
        }
    }
}
