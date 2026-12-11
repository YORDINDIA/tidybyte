package com.sakshammittal.tidybyte.core.media

import android.os.SystemClock
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sakshammittal.tidybyte.core.data.db.TidyDatabase
import com.sakshammittal.tidybyte.core.media.api.LibraryChange
import com.sakshammittal.tidybyte.core.media.api.LibraryChangeSource
import com.sakshammittal.tidybyte.core.media.api.MediaKind
import com.sakshammittal.tidybyte.core.media.api.MediaQueries
import com.sakshammittal.tidybyte.core.media.api.MediaQuery
import com.sakshammittal.tidybyte.core.media.api.MediaRule
import com.sakshammittal.tidybyte.core.media.api.MediaSort
import com.sakshammittal.tidybyte.core.media.store.MediaStoreRepository
import com.sakshammittal.tidybyte.spike.Spike
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** A change feed that never fires: these tests read the library once. */
internal object NoLibraryChanges : LibraryChangeSource {
    override val epoch = MutableStateFlow(0)
    override val changes = MutableSharedFlow<LibraryChange>()
    override suspend fun sync() = Unit
}

/**
 * AND-03 on the `scripts/fixtures/seed.py` library (4,689 files, not owned by the app). Counts are scoped to the
 * seed folders, so other media on the emulator does not change them. Each pushed-down SQL clause runs here once,
 * because only MediaProvider can say whether it accepts the selection.
 */
@RunWith(AndroidJUnit4::class)
class MediaStoreRepositoryDeviceTest {
    private lateinit var db: TidyDatabase
    private lateinit var repo: MediaStoreRepository

    @Before
    fun setUp() {
        Spike.grantMediaRead()
        db = Room.inMemoryDatabaseBuilder(Spike.ctx, TidyDatabase::class.java).build()
        repo = MediaStoreRepository(Spike.ctx, db.moves(), NoLibraryChanges)
        val bulk = runBlocking { repo.query(MediaQueries.album("Pictures/TBSeed/Bulk/")).size }
        assumeTrue("seed.py fixtures missing (bulk=$bulk)", bulk >= 4500)
    }

    @After
    fun tearDown() = db.close()

    @Test
    fun seededSetsHaveTheSeedCounts() = runBlocking {
        val screenshots = repo.query(MediaQueries.screenshots)
            .count { it.relativePath in setOf("Pictures/Screenshots/", "DCIM/Screenshots/") }
        val recordings = repo.query(MediaQueries.screenRecordings)
            .count { it.relativePath in setOf("Movies/Screen recordings/", "DCIM/Screen recordings/") }
        val chat = repo.query(MediaQueries.chatMedia(CHAT_FOLDERS)).size
        val large = repo.query(MediaQueries.largeFiles(50_000_000)).count { it.relativePath.startsWith("Movies/TBSeed/") }
        Spike.log("W1A seed counts screenshots=$screenshots recordings=$recordings chat=$chat large=$large")
        assertEquals(8, screenshots)
        assertEquals(3, recordings)
        assertEquals(12, chat)
        assertEquals(3, large)
    }

    @Test
    fun fullQueryIsUnder1500ms() = runBlocking {
        repo.count()
        val start = SystemClock.elapsedRealtime()
        val all = repo.query(MediaQueries.all)
        val ms = SystemClock.elapsedRealtime() - start
        Spike.log("W1A full query items=${all.size} ms=$ms")
        assertTrue("items=${all.size}", all.size >= 4689)
        assertTrue("full query took $ms ms", ms < 1500)
    }

    /** Each pushed-down clause (kind, date, size, folder, prefix, screenshot) must keep exactly the predicate's result. */
    @Test
    fun pushedDownClausesMatchThePredicate() = runBlocking {
        val all = repo.query(MediaQueries.all)
        val cutoff = all.map { it.dateMs }.sorted()[all.size / 2]
        listOf(
            MediaQuery(kind = MediaKind.Video),
            MediaQuery(takenAtOrBeforeMs = cutoff, sort = MediaSort.OldestFirst),
            MediaQueries.largeFiles(1_000_000),
            MediaQueries.album("pictures/tbseed/BULK/"),
            MediaQueries.chatMedia(CHAT_FOLDERS),
            MediaQuery(require = MediaRule.Screenshot),
            MediaQueries.textPhotoCandidates(cutoff),
        ).forEach { q ->
            val expected = all.filter(q::matches).sortedWith(q.sort.comparator)
            Spike.log("W1A parity ${q.kind} ${q.folders}${q.pathPrefixes} require=${q.require} -> ${expected.size}")
            assertEquals(q.toString(), expected, repo.query(q))
        }
        assertEquals(all.size, repo.count())
        assertEquals(all.associateBy { it.key }, repo.items(all.map { it.key }))
    }

    private companion object {
        val CHAT_FOLDERS = setOf(
            "Pictures/WhatsApp/",
            "Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Images/",
            "Pictures/Telegram/",
        )
    }
}
