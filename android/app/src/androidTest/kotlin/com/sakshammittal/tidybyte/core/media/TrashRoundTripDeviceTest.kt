package com.sakshammittal.tidybyte.core.media

import androidx.room.Room
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sakshammittal.tidybyte.app.MainActivity
import com.sakshammittal.tidybyte.core.data.db.TidyDatabase
import com.sakshammittal.tidybyte.core.data.guard.FingerprintAssetKeyGuard
import com.sakshammittal.tidybyte.core.media.access.AndroidAccessRepository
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
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * SAFE-04, SAFE-07, SAFE-20 on a device: the real engine trashes 50 seeded items the app does not own (Allow is
 * pressed with the `docs/SPIKES.md` selectors, or no dialog shows with MANAGE_MEDIA), then restores them.
 */
@RunWith(AndroidJUnit4::class)
class TrashRoundTripDeviceTest {

    @Test
    fun trash50ThenRestore50() = runBlocking {
        Spike.grantMediaRead()
        val db = Room.inMemoryDatabaseBuilder(Spike.ctx, TidyDatabase::class.java).build()
        val access = AndroidAccessRepository(Spike.ctx)
        assumeTrue("needs full read access", access.state.value.media == MediaAccess.Full)
        val media = MediaStoreRepository(Spike.ctx, db.moves(), NoLibraryChanges)
        val items = media.query(MediaQueries.album("Pictures/TBSeed/Bulk/")).takeLast(50)
        assumeTrue("seed.py bulk set missing", items.size == 50)

        markOnboarded()
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            val consent = Consent(scenario)
            var step = 0
            // Consent.run blocks on UiAutomator; runBlocking keeps it on the instrumentation thread, not main.
            val engine = MediaStoreMutations(
                Spike.ctx,
                access,
                { consent.run(it, "w1a-roundtrip-${step++}", Answer.Allow).ok },
                db.moves(),
                FingerprintAssetKeyGuard(db.fingerprints(), media, access),
                media,
            )
            val trashed = engine.trash(items)
            try {
                Spike.log("W1A trash affected=${trashed.affected.size} declined=${trashed.declined}")
                assertEquals(items.map { it.key }.toSet(), trashed.affected)
            } finally {
                val restored = engine.restore(trashed.restoreItems)
                Spike.log("W1A restore affected=${restored.affected.size} declined=${restored.declined}")
                assertEquals(trashed.affected, restored.affected)
                db.close()
            }
        }
    }
}
