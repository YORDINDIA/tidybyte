package com.sakshammittal.tidybyte.feature.swipe.session

import android.provider.MediaStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.room.Room
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sakshammittal.tidybyte.app.MainActivity
import com.sakshammittal.tidybyte.core.data.db.TidyDatabase
import com.sakshammittal.tidybyte.core.data.guard.FingerprintAssetKeyGuard
import com.sakshammittal.tidybyte.core.data.ledger.RoomCleanupLedger
import com.sakshammittal.tidybyte.core.data.prefs.Preferences
import com.sakshammittal.tidybyte.core.media.NoLibraryChanges
import com.sakshammittal.tidybyte.core.media.access.AndroidAccessRepository
import com.sakshammittal.tidybyte.core.media.api.MediaAccess
import com.sakshammittal.tidybyte.core.media.api.MediaItem
import com.sakshammittal.tidybyte.core.media.api.MediaQueries
import com.sakshammittal.tidybyte.core.media.api.SwipeFilter
import com.sakshammittal.tidybyte.core.media.delete.CleanupDeleteFlow
import com.sakshammittal.tidybyte.core.media.mutation.MediaStoreMutations
import com.sakshammittal.tidybyte.core.media.store.MediaStoreRepository
import com.sakshammittal.tidybyte.feature.swipe.album.newAlbumPath
import com.sakshammittal.tidybyte.feature.swipe.deck.DeckAction
import com.sakshammittal.tidybyte.spike.Answer
import com.sakshammittal.tidybyte.spike.Consent
import com.sakshammittal.tidybyte.spike.Spike
import com.sakshammittal.tidybyte.spike.query
import com.sakshammittal.tidybyte.testing.markOnboarded
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

/**
 * The completion screen's Delete on a device (AND-18, AND-17): three of five seeded photos marked, two filed into a
 * new album, the deck finished, then Delete 3. At most two system dialogs (the trash request, then the write request
 * for the moves; none with MANAGE_MEDIA), the two files in `Pictures/<Album>/`, three in the trash, and the stats
 * match. Needs `seed.py` (the `Pictures/TBSeed/Bulk/` set) and full media access. The end restores the trash and
 * moves the two files back.
 */
@RunWith(AndroidJUnit4::class)
class CompletionDeviceTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val dbName = "w4a-completion-device.db"
    private lateinit var db: TidyDatabase
    private lateinit var seeds: List<MediaItem>

    private val access by lazy { AndroidAccessRepository(Spike.ctx) }
    private val preferences by lazy {
        Preferences(PreferenceDataStoreFactory.create(scope = scope, produceFile = { File(Spike.ctx.cacheDir, "w4a-device.preferences_pb") }))
    }

    @Before
    fun setUp() = runBlocking {
        Spike.grantMediaRead()
        assumeTrue("needs full read access", access.state.value.media == MediaAccess.Full)
        Spike.ctx.deleteDatabase(dbName)
        db = Room.databaseBuilder(Spike.ctx, TidyDatabase::class.java, dbName).build()
        seeds = media().query(MediaQueries.album("Pictures/TBSeed/Bulk/")).take(5)
        assumeTrue("seed.py bulk set missing", seeds.size == 5)
    }

    @After
    fun tearDown() {
        scope.cancel()
        if (::db.isInitialized) db.close()
        Spike.ctx.deleteDatabase(dbName)
    }

    private fun media() = MediaStoreRepository(Spike.ctx, db.moves(), NoLibraryChanges)

    @Test
    fun threeMarksTwoFiledFinishThenDeleteAsksAtMostTwice() = runBlocking {
        markOnboarded()
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            val consent = Consent(scenario)
            val dialogs = AtomicInteger()
            val media = media()
            // Consent.run blocks on UiAutomator: the session calls it on Main, so move it to IO.
            val engine = MediaStoreMutations(
                Spike.ctx, access,
                { withContext(Dispatchers.IO) { consent.run(it, "w4a-${dialogs.incrementAndGet()}", Answer.Allow).ok } },
                db.moves(), FingerprintAssetKeyGuard(db.fingerprints(), media, access), media,
            )
            val ledger = RoomCleanupLedger(db.ledger(), db.compression(), preferences)
            val album = newAlbumPath("TBW4A${System.currentTimeMillis() % 100_000}", emptyList())
            val vm = withContext(Dispatchers.Main) {
                SwipeSessionViewModel(
                    SavedStateHandle(), SwipeFilter.Custom("seeds"), "w4aDevice", media, db.deck(), db.moves(), engine,
                    CleanupDeleteFlow(media, access, engine, ledger), access, preferences, scope, customKeys = { seeds.map { it.key } },
                ).also { it.idle() }
            }
            val marked = mutableListOf<MediaItem>()
            val filed = mutableListOf<MediaItem>()
            try {
                withContext(Dispatchers.Main) {
                    while (!vm.upcoming.isNullOrEmpty()) {
                        val item = vm.upcoming!!.first().item
                        if (marked.size < 3) {
                            marked += item
                            vm.decide(item, DeckAction.Delete)
                        } else {
                            filed += item
                            vm.decide(item, DeckAction.Album)
                            vm.pickAlbum(album)
                        }
                        vm.idle()
                    }
                }
                assertTrue(vm.showCompletion)
                // SAFE-14: nothing is written before Delete.
                assertEquals(0, dialogs.get())
                withContext(Dispatchers.Main) { vm.commit()!! }.join()
                val asked = dialogs.get()
                assertTrue("system dialogs: $asked", asked <= 2)
                assertEquals(emptyList<String>(), vm.pending)
                assertEquals(3, vm.stats.deleted)
                assertEquals(2, vm.stats.filed)
                assertEquals(marked.sumOf { it.sizeBytes }, vm.stats.deletedBytes)
                assertEquals(filed.map { it.id }.toSet(), media().query(MediaQueries.album(album)).map { it.id }.toSet())
                val rows = query(
                    MediaStore.Files.getContentUri(seeds[0].volume), "_id IN (${marked.joinToString(",") { it.id.toString() }})",
                    matchTrashed = MediaStore.MATCH_INCLUDE,
                )
                assertEquals(marked.map { it.id to 1 }.toSet(), rows.map { it.id to it.trashed }.toSet())
            } finally {
                withContext(Dispatchers.Main) { vm.viewModelScope.cancel() }
                val notice = (vm.notice as? SessionNotice.Deleted)?.outcome?.notice
                if (notice != null) vm.restore(notice).join()
                engine.reverseMoves(filed.map { it.key })
                val keys = seeds.map { it.key }
                assertEquals("the original five photos returned to their album", keys.toSet(),
                    media.items(keys).values.filter { it.relativePath == "Pictures/TBSeed/Bulk/" }.map { it.key }.toSet())
            }
        }
    }
}
