package com.sakshammittal.tidybyte.feature.swipe.session

import android.provider.MediaStore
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
import com.sakshammittal.tidybyte.spike.query
import com.sakshammittal.tidybyte.testing.markOnboarded
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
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

/**
 * The swipe session on a device (AND-16, AND-19): five seeded photos marked, one confirm, the system trash dialog
 * (Allow pressed with UiAutomator, or none with MANAGE_MEDIA), five in the trash and one ledger row of kind Swipe.
 * A second session keeps its marks for later; a new session on a reopened database file has them back. The real
 * `am kill` step is in the manual QA script: killing the app process also kills this test.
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
        seeds = media().query(MediaQueries.album("Pictures/TBSeed/Bulk/")).take(5)
        assumeTrue("seed.py bulk set missing", seeds.size == 5)
    }

    @After
    fun tearDown() {
        scope.cancel()
        if (::db.isInitialized) db.close()
        Spike.ctx.deleteDatabase(dbName)
    }

    private fun open() = Room.databaseBuilder(Spike.ctx, TidyDatabase::class.java, dbName).build()

    private fun media() = MediaStoreRepository(Spike.ctx, db.moves(), NoLibraryChanges)

    /** The real engine. Consent.run blocks on UiAutomator: the session calls it on Main, so move it to IO. */
    private fun engine(scenario: ActivityScenario<MainActivity>, tag: String): MediaStoreMutations {
        val consent = Consent(scenario)
        var step = 0
        val media = media()
        return MediaStoreMutations(
            Spike.ctx, access, { withContext(Dispatchers.IO) { consent.run(it, "w3a-$tag-${step++}", Answer.Allow).ok } }, db.moves(),
            FingerprintAssetKeyGuard(db.fingerprints(), media, access), media,
        )
    }

    /** A session over the seeds, as a tool deck with its own key, so its marks are saved. */
    private suspend fun session(scenario: ActivityScenario<MainActivity>, tag: String): SwipeSessionViewModel = withContext(Dispatchers.Main) {
        val media = media()
        val engine = engine(scenario, tag)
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
        markOnboarded()
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            val vm = session(scenario, "commit")
            try {
                vm.markAll()
                assertEquals(5, vm.pending.size)
                withContext(Dispatchers.Main) { vm.commit()!! }.join()
                assertTrue(vm.notice is SessionNotice.Deleted)
                assertEquals(emptyList<String>(), vm.pending)
                val rows = query(
                    MediaStore.Files.getContentUri(seeds[0].volume), "_id IN (${seeds.joinToString(",") { it.id.toString() }})",
                    matchTrashed = MediaStore.MATCH_INCLUDE,
                )
                assertEquals(seeds.map { it.id to 1 }.toSet(), rows.map { it.id to it.trashed }.toSet())
                assertEquals(listOf(CleanupKind.Swipe to 5), db.ledger().all().first().map { it.kind to it.itemCount })
            } finally {
                withContext(Dispatchers.Main) { vm.viewModelScope.cancel() }
                val notice = (vm.notice as? SessionNotice.Deleted)?.outcome?.notice
                if (notice != null) vm.restore(notice).join()
                val keys = seeds.map { it.key }
                assertEquals("all swipe fixtures returned", keys.toSet(), media().items(keys).keys)
            }
        }
    }

    @Test
    fun keepForLaterMarksComeBackAfterARelaunch() = runBlocking {
        markOnboarded()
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
            assertTrue(second.showCompletion)
            withContext(Dispatchers.Main) { second.viewModelScope.cancel() }
        }
    }
}
