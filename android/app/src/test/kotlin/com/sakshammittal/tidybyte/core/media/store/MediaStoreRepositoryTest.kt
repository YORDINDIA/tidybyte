package com.sakshammittal.tidybyte.core.media.store

import android.content.ContentValues
import android.provider.MediaStore
import android.provider.MediaStore.Files.FileColumns
import android.provider.MediaStore.MediaColumns
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sakshammittal.tidybyte.core.data.db.AssetFingerprint
import com.sakshammittal.tidybyte.core.data.db.MAX_SQL_ARGS
import com.sakshammittal.tidybyte.core.data.db.MoveState
import com.sakshammittal.tidybyte.core.data.db.PendingMove
import com.sakshammittal.tidybyte.core.data.db.TidyDatabase
import com.sakshammittal.tidybyte.core.data.guard.FingerprintAssetKeyGuard
import com.sakshammittal.tidybyte.core.media.api.Album
import com.sakshammittal.tidybyte.core.media.api.MediaQueries
import com.sakshammittal.tidybyte.core.media.api.MediaQuery
import com.sakshammittal.tidybyte.core.media.api.MediaSort
import com.sakshammittal.tidybyte.fakes.FakeAccessRepository
import com.sakshammittal.tidybyte.fakes.FakeMediaRepository
import com.sakshammittal.tidybyte.fakes.FakeMediaStore
import com.sakshammittal.tidybyte.fakes.mediaItem
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import com.sakshammittal.tidybyte.core.media.api.MediaItem
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MediaStoreRepositoryTest {
    private val context = ApplicationProvider.getApplicationContext<android.content.Context>()
    private lateinit var store: FakeMediaStore
    private lateinit var db: TidyDatabase
    private val changes = FakeMediaRepository()
    private var volumes = setOf("external_primary")
    private lateinit var repo: MediaStoreRepository

    @Before
    fun setUp() {
        store = FakeMediaStore.install()
        db = Room.inMemoryDatabaseBuilder(context, TidyDatabase::class.java).allowMainThreadQueries().build()
        repo = MediaStoreRepository(context, db.moves(), changes) { volumes }
    }

    @After
    fun tearDown() = db.close()

    @Test
    fun failedAlbumAndCountReadsDoNotCacheAnEmptyLibrary() = runTest {
        store.add(mediaItem(1, relativePath = "Pictures/Family/"))
        store.nullCursor = true
        assertTrue(runCatching { repo.count() }.exceptionOrNull() is IllegalStateException)
        assertTrue(runCatching { repo.albums() }.exceptionOrNull() is IllegalStateException)
        store.nullCursor = false
        assertEquals(1, repo.count())
        assertEquals("Family", repo.albums().single().name)
    }

    @Test
    fun trashReadDistinguishesAnUnavailableProviderFromAnEmptyFolder() = runTest {
        assertTrue(repo.trashed().isEmpty())
        store.nullCursor = true
        assertTrue(runCatching { repo.trashed() }.exceptionOrNull() is IllegalStateException)
        store.nullCursor = false
        store.insert(store.values(mediaItem(1), trashed = true).apply { put(MediaColumns.DATE_EXPIRES, 900L) })
        store.insert(store.values(mediaItem(2), trashed = true).apply { put(MediaColumns.DATE_EXPIRES, 500L) })
        store.add(mediaItem(3))
        val trash = repo.trashed()
        assertEquals(listOf(2L, 1L), trash.map { it.item.id })
        assertEquals(listOf(500L, 900L), trash.map { it.expiresAtSec })
    }

    @Test
    fun cursorMapsEveryColumn() = runTest {
        val video = mediaItem(7, displayName = "clip.mp4", relativePath = "Movies/", mimeType = "video/mp4", isFavorite = true)
        store.add(video)
        assertEquals(listOf(video), repo.query(MediaQueries.all))
    }

    @Test
    fun nullColumnsReadAsUnknown() = runTest {
        store.insert(
            store.values(mediaItem(1)).apply {
                putNull(MediaColumns.DATE_TAKEN)
                putNull(MediaColumns.RELATIVE_PATH)
                putNull(MediaColumns.DISPLAY_NAME)
                putNull(MediaColumns.DURATION)
            },
        )
        val item = repo.query(MediaQueries.all).single()
        assertNull(item.dateTakenMs)
        assertEquals(1000L, item.dateMs)
        assertEquals("", item.relativePath)
        assertEquals("", item.displayName)
        assertEquals(0L, item.durationMs)
    }

    /** SAFE-19: an unknown SIZE reads as 0, sorts last in Largest First and never passes a size bound. */
    @Test
    fun safe19_unknownSizeIsZeroSortsLastAndFailsSizeBound() = runTest {
        store.insert(store.values(mediaItem(1)).apply { putNull(MediaColumns.SIZE) })
        store.add(mediaItem(2, sizeBytes = 5), mediaItem(3, sizeBytes = 9))
        val largest = repo.query(MediaQuery(sort = MediaSort.LargestFirst))
        assertEquals(listOf(3L, 2L, 1L), largest.map { it.id })
        assertEquals(0L, largest.last().sizeBytes)
        assertEquals(listOf(3L, 2L), repo.query(MediaQueries.largeFiles(1)).map { it.id })
    }

    @Test
    fun leavesOutTrashedPendingAndNonMediaRows() = runTest {
        store.add(mediaItem(1))
        store.insert(store.values(mediaItem(2), trashed = true))
        store.insert(store.values(mediaItem(3), pending = true))
        store.insert(store.values(mediaItem(4, mimeType = "audio/mpeg")).apply { put(FileColumns.MEDIA_TYPE, FileColumns.MEDIA_TYPE_AUDIO) })
        assertEquals(listOf(1L), repo.query(MediaQueries.all).map { it.id })
        assertEquals(1, repo.count())
        assertEquals(setOf("external_primary:1"), repo.items((1L..4L).map { "external_primary:$it" }).keys)
        assertTrue(store.queries.all { it.matchTrashed == MediaStore.MATCH_EXCLUDE })
    }

    @Test
    fun readsEveryAttachedVolumeOnceAndKeysByVolume() = runTest {
        volumes = setOf("external_primary", "1234-abcd")
        store.add(mediaItem(1), mediaItem(1, volume = "1234-abcd", dateTakenMs = 5_000), mediaItem(2, volume = "dead-beef"))
        assertEquals(listOf("1234-abcd:1", "external_primary:1"), repo.query(MediaQueries.all).map { it.key })
        assertEquals(volumes, store.queries.map { it.volume }.toSet())
        assertEquals(2, store.queries.size)
        assertEquals(2, repo.count())
        // A detached volume and a malformed key are absent, not an error.
        assertEquals(setOf("1234-abcd:1"), repo.items(listOf("1234-abcd:1", "dead-beef:2", "nonsense", "external_primary:x")).keys)
    }

    @Test
    fun reconciliationDistinguishesUnavailableFromMissingAndRetries() = runTest {
        val item = mediaItem(1)
        store.add(item)
        store.nullCursor = true
        assertNull(repo.itemsForReconciliation(listOf(item.key)))
        // items() is the display read: a failed chunk reads as empty, not as an error.
        assertEquals(emptyMap<String, MediaItem>(), repo.items(listOf(item.key)))
        store.nullCursor = false
        assertEquals(mapOf(item.key to item), repo.itemsForReconciliation(listOf(item.key)))
        assertEquals(emptyMap<String, MediaItem>(), repo.itemsForReconciliation(listOf("external_primary:999")))
    }

    @Test
    fun reconciliationKeepsDetachedVolumeInconclusiveUntilItReattaches() = runTest {
        val removable = mediaItem(7, volume = "1234-abcd")
        val primary = mediaItem(1)
        store.add(removable, primary)
        val keys = listOf(removable.key, primary.key)

        assertNull(repo.itemsForReconciliation(keys))
        assertTrue(store.queries.isEmpty())
        volumes = volumes + "1234-abcd"
        assertEquals(mapOf(removable.key to removable, primary.key to primary), repo.itemsForReconciliation(keys))
        assertEquals(emptyMap<String, MediaItem>(), repo.itemsForReconciliation(listOf("1234-abcd:999")))
    }

    @Test
    fun fullReconciliationRejectsMissingVolumesAndIncompleteCursors() = runTest {
        val removable = mediaItem(7, volume = "1234-abcd")
        val primary = mediaItem(1)
        store.add(removable, primary)
        assertNull(repo.queryForReconciliation(MediaQueries.all, listOf(removable.key)))
        assertTrue(store.queries.isEmpty())
        volumes = volumes + "1234-abcd"
        store.nullCursor = true
        assertNull(repo.queryForReconciliation(MediaQueries.all, listOf(removable.key)))
        store.nullCursor = false
        assertEquals(setOf(primary, removable), repo.queryForReconciliation(MediaQueries.all, listOf(removable.key))?.toSet())
    }

    @Test
    fun fingerprintRemapKeepsDetachedRowsUntilACompleteReadSucceeds() = runTest {
        val removable = mediaItem(7, volume = "1234-abcd")
        val primary = mediaItem(1)
        store.add(removable, primary)
        val fingerprints = listOf(AssetFingerprint.of(removable), AssetFingerprint.of(primary))
        db.fingerprints().upsert(fingerprints)
        val guard = FingerprintAssetKeyGuard(db.fingerprints(), repo, FakeAccessRepository())
        assertTrue(guard.onVersionChanged().skipped)
        assertEquals(fingerprints.toSet(), db.fingerprints().all().toSet())
        volumes = volumes + "1234-abcd"
        val remap = guard.onVersionChanged()
        assertTrue(!remap.skipped)
        assertEquals(0, remap.dropped)
        assertEquals(fingerprints.toSet(), db.fingerprints().all().toSet())
    }

    @Test
    fun itemsChunksIdsAtTheSqlArgumentLimit() = runTest {
        store.add(*(1L..1000L).map { mediaItem(it) }.toTypedArray())
        store.queries.clear()
        val wanted = (1L..1000L).map { "external_primary:$it" } + listOf("external_primary:5000", "external_primary:6000")
        val found = repo.items(wanted)
        assertEquals((1L..1000L).map { "external_primary:$it" }.toSet(), found.keys)
        assertEquals(listOf(MAX_SQL_ARGS, 102), store.queries.map { q -> q.args.size - MEDIA_ARGS.size })
    }

    @Test
    fun likePatternsEscapePercentAndUnderscore() = runTest {
        val sale = mediaItem(1, relativePath = "Pictures/50%_off/")
        store.add(sale, mediaItem(2, relativePath = "Pictures/50XYoff/"), mediaItem(3, relativePath = "Pictures/50%_off/Sub/"))
        val (selection, args) = MediaStoreRepository.prefilter(MediaQueries.album(sale.relativePath))
        // The SQL alone must already drop the wildcard look-alike.
        val sqlIds = context.contentResolver.queryFiles("external_primary", arrayOf(MediaColumns._ID), selection, args)!!
            .use { c -> buildList { while (c.moveToNext()) add(c.getLong(0)) } }
        assertEquals(listOf(1L), sqlIds)
        assertEquals(listOf(sale), repo.query(MediaQueries.album("pictures/50%_OFF/")))
        assertEquals(listOf(3L, 1L), repo.query(MediaQueries.chatMedia(setOf("Pictures/50%_off/"))).map { it.id })
        assertTrue(store.queries.last().selection!!.contains("LIKE ? ESCAPE ?"))
    }

    @Test
    fun likeLiteralWidensOnlyWhatSqliteCannotFold() {
        assertEquals("a\\%b\\_c\\\\d", likeLiteral("a%b_c\\d"))
        assertEquals("P_ctur", likeLiteral("Pictur"))
        assertEquals("caf_/_", likeLiteral("café/😀"))
    }

    @Test
    fun albumsAreFoldersPlusQueuedMoveTargets() = runTest {
        store.add(
            mediaItem(1, relativePath = "Pictures/Trips/"),
            mediaItem(2, relativePath = "Pictures/Trips/"),
            mediaItem(3, relativePath = "DCIM/Camera/"),
        )
        fun move(key: String, to: String, state: MoveState = MoveState.Queued) =
            PendingMove(key, null, "s1", "DCIM/Camera/", to, state, 1, null)
        db.moves().upsert(move("external_primary:3", "Pictures/Beach/"))
        db.moves().upsert(move("external_primary:9", "pictures/trips/"))
        db.moves().upsert(move("external_primary:8", "Pictures/Old/", MoveState.Applied))
        assertEquals(
            listOf(
                Album("Pictures/Beach/", "Beach", 0, null, pendingOnly = true),
                Album("DCIM/Camera/", "Camera", 1, "external_primary:3"),
                Album("Pictures/Trips/", "Trips", 2, "external_primary:2"),
            ),
            repo.albums(),
        )
    }

    @Test
    fun albumsReuseTheFolderSnapshotUntilTheLibraryEpochChanges() = runTest {
        store.add(mediaItem(1, relativePath = "Pictures/Trips/"))
        repo.albums()
        store.queries.clear()

        // Opening another picker only reads the move queue. It does not scan
        // every MediaStore row again.
        val first = repo.albums()
        repeat(99) {
            assertEquals(first, repo.albums())
        }
        assertTrue(store.queries.isEmpty())

        changes.emitChange(changedKeys = setOf("external_primary:1"))
        repo.albums()
        assertEquals(1, store.queries.size)
    }

    /** SAFE-03: reading the library never writes to it (the fake provider fails on any write). */
    @Test
    fun safe03_readsNeverWrite() = runTest {
        store.add(mediaItem(1))
        repo.query(MediaQueries.all)
        repo.items(listOf("external_primary:1"))
        repo.count()
        repo.albums()
        assertEquals(1, repo.count())
    }

    @Test
    fun changeFeedIsTheInjectedSource() = runTest {
        changes.emitChange(removedKeys = setOf("external_primary:1"))
        repo.sync()
        assertEquals(1, repo.epoch.value)
        assertEquals(setOf("external_primary:1"), repo.changes.first().removedKeys)
        assertEquals(1, changes.syncCalls)
    }

    @Test
    fun rawRowWithoutDateTakenPassesTheDateBound() = runTest {
        store.insert(ContentValues(store.values(mediaItem(1, dateModifiedMs = 4_000))).apply { putNull(MediaColumns.DATE_TAKEN) })
        store.add(mediaItem(2, dateTakenMs = 9_000))
        assertEquals(listOf(1L), repo.query(MediaQuery(takenAtOrBeforeMs = 5_000)).map { it.id })
    }
}
