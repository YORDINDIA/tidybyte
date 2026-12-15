package com.sakshammittal.tidybyte.feature.storage

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.room.Room
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sakshammittal.tidybyte.app.MainActivity
import com.sakshammittal.tidybyte.core.data.api.CleanupKind
import com.sakshammittal.tidybyte.core.data.db.TidyDatabase
import com.sakshammittal.tidybyte.core.data.guard.FingerprintAssetKeyGuard
import com.sakshammittal.tidybyte.core.data.ledger.RoomCleanupLedger
import com.sakshammittal.tidybyte.core.data.prefs.Preferences
import com.sakshammittal.tidybyte.core.media.NoLibraryChanges
import com.sakshammittal.tidybyte.core.media.access.AndroidAccessRepository
import com.sakshammittal.tidybyte.core.media.api.MediaAccess
import com.sakshammittal.tidybyte.core.media.api.MediaQueries
import com.sakshammittal.tidybyte.core.media.delete.CleanupDeleteFlow
import com.sakshammittal.tidybyte.core.media.mutation.MediaStoreMutations
import com.sakshammittal.tidybyte.core.media.store.MediaStoreRepository
import com.sakshammittal.tidybyte.spike.Answer
import com.sakshammittal.tidybyte.spike.Consent
import com.sakshammittal.tidybyte.spike.Spike
import com.sakshammittal.tidybyte.testing.markOnboarded
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** SAFE-20. Exercise the Recently Deleted selection, consent and ledger using only seed.py fixtures. */
@RunWith(AndroidJUnit4::class)
class TrashRestoreTest {
    @Test
    fun threeTrashedPhotosRestoreTwoAndOneStays(): Unit = runBlocking {
        Spike.grantMediaRead()
        val access = AndroidAccessRepository(Spike.ctx)
        assumeTrue("needs full read access", access.state.value.media == MediaAccess.Full)
        val db = Room.inMemoryDatabaseBuilder(Spike.ctx, TidyDatabase::class.java).build()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val media = MediaStoreRepository(Spike.ctx, db.moves(), NoLibraryChanges)
            val photos = media.query(MediaQueries.album("Pictures/TBSeed/Bulk/"))
                .filter { it.displayName.startsWith("bulk_") }.take(3)
            assumeTrue("needs 3 seeded photos", photos.size == 3)
            val keys = photos.map { it.key }.toSet()
            val chosen = photos.take(2)
            val prefs = Preferences(
                PreferenceDataStoreFactory.create(scope = scope, produceFile = {
                    File(Spike.ctx.cacheDir, "restore-${System.nanoTime()}.preferences_pb")
                }),
            )
            val ledger = RoomCleanupLedger(db.ledger(), db.compression(), prefs)
            markOnboarded()
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                val consent = Consent(scenario)
                var step = 0
                val mutations = MediaStoreMutations(
                    Spike.ctx, access,
                    { withContext(Dispatchers.IO) { consent.run(it, "recent-${step++}", Answer.Allow).ok } },
                    db.moves(), FingerprintAssetKeyGuard(db.fingerprints(), media, access), media,
                )
                val flow = CleanupDeleteFlow(media, access, mutations, ledger)
                val outcome = flow.delete(CleanupKind.Swipe, photos)
                val vm = withContext(Dispatchers.Main) { RecentlyDeletedViewModel(SavedStateHandle(), media, flow, scope) }
                try {
                    assertEquals(keys, outcome.credited.map { it.key }.toSet())
                    val loaded = withTimeout(30_000) { vm.state.first { it.loaded || it.readFailed } }
                    val rows = loaded.rows.filter { it.item.key in keys }
                    assertEquals(keys, rows.map { it.item.key }.toSet())
                    rows.forEach { assertTrue("expected about 30 days", it.daysLeft in 28..30) }
                    withContext(Dispatchers.Main) {
                        chosen.forEach { vm.toggle(it.key) }
                        vm.restoreSelected()
                    }
                    val done = withTimeout(90_000) {
                        vm.state.first { it.restored == 2 && !it.restoring && it.rows.count { row -> row.item.key in keys } == 1 }
                    }
                    assertTrue(done.selected.isEmpty())
                    assertEquals(listOf(photos.last().key), done.rows.map { it.item.key }.filter { it in keys })
                    assertEquals(chosen.map { it.key }.toSet(), media.items(keys).keys)
                    val debit = db.ledger().all().first().single { it.kind == CleanupKind.Restored }
                    assertEquals(-2, debit.itemCount)
                    assertEquals(-chosen.sumOf { it.sizeBytes }, debit.freedBytes)
                } finally {
                    vm.viewModelScope.cancel()
                    val remaining = media.trashed().map { it.item }.filter { it.key in keys }
                    if (remaining.isNotEmpty()) mutations.restore(remaining)
                    assertEquals("all three fixtures returned", keys, media.items(keys).keys)
                }
            }
        } finally {
            scope.cancel()
            db.close()
        }
    }
}
