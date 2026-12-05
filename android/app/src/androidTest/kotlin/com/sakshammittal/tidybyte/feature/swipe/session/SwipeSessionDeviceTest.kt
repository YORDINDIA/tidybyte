package com.sakshammittal.tidybyte.feature.swipe.session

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
import com.sakshammittal.tidybyte.core.media.api.MediaItem
import com.sakshammittal.tidybyte.core.media.api.MediaQueries
import com.sakshammittal.tidybyte.core.media.api.SwipeFilter
import com.sakshammittal.tidybyte.core.media.delete.CleanupDeleteFlow
import com.sakshammittal.tidybyte.core.media.mutation.MediaStoreMutations
import com.sakshammittal.tidybyte.core.media.store.MediaStoreRepository
import com.sakshammittal.tidybyte.feature.swipe.deck.DeckAction
import com.sakshammittal.tidybyte.spike.Answer
import com.sakshammittal.tidybyte.spike.Consent
import com.sakshammittal.tidybyte.spike.Spike
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * The swipe session on a device (AND-16, AND-19): five seeded photos marked, one confirm, the system trash dialog
 * (Allow pressed with UiAutomator, or none with MANAGE_MEDIA), five in the trash and one ledger row of kind Swipe.
 * A second session keeps its marks for later; a relaunch (a new session on the same database file) has them back.
 * Needs `seed.py` (the `Pictures/TBSeed/Bulk/` set) and full media access. The trashed photos are restored at the end.
 */
@RunWith(AndroidJUnit4::class)
class SwipeSessionDeviceTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val dbName = "w3a-session-device.db"
    private lateinit var db: TidyDatabase
    private lateinit var seeds: List<MediaItem>

    private val access by lazy { AndroidAccessRepository(Spike.ctx) }
    private val preferences by lazy {
        Preferences(PreferenceDataStoreFactory.create(scope = scope, produceFile = { File(Spike.ctx.cacheDir, "w3a-device.preferences_pb") }))
    }

    @Before
    fun setUp() = runBlocking {
        Spike.grantMediaRead()
        assumeTrue("needs full read access", access.state.value.media == MediaAccess.Full)
        Spike.ctx.deleteDatabase(dbName)
        db = open()
        seeds = MediaStoreRepository(Spike.ctx, db.moves(), NoLibraryChanges).query(MediaQueries.album("Pictures/TBSeed/Bulk/")).take(5)
        assumeTrue("seed.py bulk set missing", seeds.size == 5)
    }

    @After
    fun tearDown() {
        scope.cancel()
        if (::db.isInitialized) db.close()
        Spike.ctx.deleteDatabase(dbName)
    }

    private fun open() = Room.databaseBuilder(Spike.ctx, TidyDatabase::class.java, dbName).build()

    /** A session over the seeds, as a tool deck with its own key, so its marks are saved. */
    private suspend fun session(scenario: ActivityScenario<MainActivity>, tag: String): SwipeSessionViewModel = withContext(Dispatchers.Main) {
        val media = MediaStoreRepository(Spike.ctx, db.moves(), NoLibraryChanges)
        val consent = Consent(scenario)
        var step = 0
        // Consent.run blocks on UiAutomator: the engine calls it from the app scope, off the main thread.
        val engine = MediaStoreMutations(
            Spike.ctx, access, { withContext(Dispatchers.IO) { consent.run(it, "w3a-$tag-${step++}", Answer.Allow).ok } }, db.moves(),
            FingerprintAssetKeyGuard(db.fingerprints(), media, access), media,
        )
        val ledger = RoomCleanupLedger(db.ledger(), db.compression(), preferences)
        SwipeSessionViewModel(
            SavedStateHandle(), SwipeFilter.Custom("seeds"), "w3aDevice", media, db.deck(), db.moves(), engine,
            CleanupDeleteFlow(media, access, engine, ledger), access, preferences, scope, customKeys = { seeds.map { it.key } },
        ).also { it.idle() }
    }

    private suspend fun SwipeSessionViewModel.markAll() = withContext(Dispatchers.Main) {
        while (!upcoming.isNullOrEmpty()) decide(upcoming!!.first().item, DeckAction.Delete)
        idle()
    }

    @Test
    fun fiveMarksOneConfirmFiveInTheTrashAndOneSwipeLedgerRow() = runBlocking {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            val vm = session(scenario, "commit")
            vm.markAll()
            assertEquals(5, vm.pending.size)
            withContext(Dispatchers.Main) { vm.commit()!! }.join()
            val trashed = vm.notice.let { it as SessionNotice.Deleted }.outcome.credited
            try {
                assertEquals(seeds.map { it.key }.toSet(), trashed.map { it.key }.toSet())
                assertEquals(emptyList<String>(), vm.pending)
                val rows = db.ledger().all().first()
                assertEquals(listOf(CleanupKind.Swipe to 5), rows.map { it.kind to it.itemCount })
            } finally {
                MediaStoreMutations(
                    Spike.ctx, access, { withContext(Dispatchers.IO) { Consent(scenario).run(it, "w3a-restore", Answer.Allow).ok } }, db.moves(),
                    FingerprintAssetKeyGuard(db.fingerprints(), MediaStoreRepository(Spike.ctx, db.moves(), NoLibraryChanges), access),
                    MediaStoreRepository(Spike.ctx, db.moves(), NoLibraryChanges),
                ).restore(trashed)
                withContext(Dispatchers.Main) { vm.viewModelScope.cancel() }
            }
        }
    }

    @Test
    fun keepForLaterMarksComeBackAfterARelaunch() = runBlocking {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            val first = session(scenario, "later")
            first.markAll()
            withContext(Dispatchers.Main) {
                first.requestExit()
                first.keepForLater()
                first.idle()
                first.viewModelScope.cancel()
            }
            db.close()
            db = open()
            val second = session(scenario, "relaunch")
            assertEquals(seeds.map { it.key }.toSet(), second.pending.toSet())
            assertEquals(0, second.upcoming?.size)
            assertEquals(SessionEnd.Marks, second.end)
            withContext(Dispatchers.Main) { second.viewModelScope.cancel() }
        }
    }
}
