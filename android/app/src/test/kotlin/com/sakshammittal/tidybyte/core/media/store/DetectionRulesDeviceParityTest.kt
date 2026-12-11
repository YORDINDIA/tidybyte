package com.sakshammittal.tidybyte.core.media.store

import android.provider.MediaStore.Files.FileColumns
import android.provider.MediaStore.MediaColumns
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sakshammittal.tidybyte.core.data.db.TidyDatabase
import com.sakshammittal.tidybyte.core.media.api.MediaItem
import com.sakshammittal.tidybyte.core.media.api.MediaKind
import com.sakshammittal.tidybyte.core.media.api.MediaQueries
import com.sakshammittal.tidybyte.core.media.api.MediaQuery
import com.sakshammittal.tidybyte.core.media.api.MediaRule
import com.sakshammittal.tidybyte.core.media.api.MediaSort
import com.sakshammittal.tidybyte.core.media.api.SwipeFilter
import com.sakshammittal.tidybyte.core.media.api.toQuery
import com.sakshammittal.tidybyte.fakes.FakeMediaRepository
import com.sakshammittal.tidybyte.fakes.FakeMediaStore
import com.sakshammittal.tidybyte.fakes.mediaItem
import java.time.ZoneOffset
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * JVM half of the detection-rule parity check: the `scripts/fixtures/seed.py` names and folders, plus rows with NULL
 * columns, odd case and LIKE wildcards. The repository (SQL pre-filter, then the predicate) must return exactly what
 * `MediaQuery.matches` accepts. `MediaStoreRepositoryDeviceTest` checks the same counts on the seeded emulator.
 */
@RunWith(AndroidJUnit4::class)
class DetectionRulesDeviceParityTest {
    private val context = ApplicationProvider.getApplicationContext<android.content.Context>()
    private lateinit var store: FakeMediaStore
    private lateinit var db: TidyDatabase
    private lateinit var repo: MediaStoreRepository
    private val library = mutableListOf<MediaItem>()
    private var nextId = 1L

    private fun add(name: String, path: String, mime: String = "image/jpeg", size: Long = 1_000_000, favorite: Boolean = false) {
        val item = mediaItem(nextId++, displayName = name, relativePath = path, mimeType = mime, sizeBytes = size, isFavorite = favorite)
        store.add(item)
        library += item
    }

    private fun video(name: String, path: String, size: Long = 5_000_000) = add(name, path, "video/mp4", size)

    @Before
    fun setUp() {
        store = FakeMediaStore.install()
        db = Room.inMemoryDatabaseBuilder(context, TidyDatabase::class.java).allowMainThreadQueries().build()
        repo = MediaStoreRepository(context, db.moves(), FakeMediaRepository()) { setOf("external_primary") }

        // seed.py screenshots (8), recordings (3), chat (12), large (3), and neighbours that must not match.
        repeat(4) { add("Screenshot_2024030$it-101010.png", "Pictures/Screenshots/", "image/png") }
        repeat(4) { add("Screenshot_2024030${it}_111010_Chrome.jpg", "DCIM/Screenshots/") }
        repeat(2) { video("Screen_recording_2024030${it}_180000.mp4", "Movies/Screen recordings/") }
        video("Screen_Recording_20240303-180000_Chrome.mp4", "DCIM/Screen recordings/")
        repeat(4) {
            add("IMG-2024030$it-WA000$it.jpg", "Pictures/WhatsApp/")
            add("IMG-2024030$it-WA001$it.jpg", "Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Images/")
            add("photo_2024-03-0${it}_19-10-00.jpg", "Pictures/Telegram/")
        }
        listOf(60_000_000L, 76_000_000L, 97_000_000L).forEachIndexed { i, size -> video("large_${i + 1}.mp4", "Movies/TBSeed/Large/", size) }
        video("clip_720p_5s.mp4", "Movies/TBSeed/Videos/")
        add("PXL_20240521_101500123.RAW-01.MP.COVER.jpg", "DCIM/TBSeed/BurstsPixel/")
        add("bulk_00000.jpg", "Pictures/TBSeed/Bulk/")
        add("fav_0.jpg", "Pictures/TBSeed/Favorites/", favorite = true)
        add("IMG_1.jpg", "DCIM/Camera/")
        add("screenshot_lower.jpg", "dcim/screenshots/")
        add("RPReplay_Final1700000000.MP4", "DCIM/", "video/mp4")
        add("Screenshot_as_video.mp4", "DCIM/Screenshots/", "video/mp4")
        add("50%_off.jpg", "Pictures/50%_off/")
        add("look-alike.jpg", "Pictures/50XYoff/")
        add("café.jpg", "Pictures/Café/")
        // The predicate's `startsWith("video/")` is case-sensitive, so a photo query keeps this row.
        add("upper.mp4", "DCIM/", "VIDEO/MP4")

        // NULL columns: the SQL pre-filter must not drop what the predicate keeps.
        fun raw(id: Long, mutate: android.content.ContentValues.() -> Unit) {
            val base = mediaItem(id)
            store.insert(store.values(base).apply(mutate))
        }
        raw(900) { putNull(MediaColumns.RELATIVE_PATH) }
        raw(901) { putNull(MediaColumns.SIZE) }
        raw(902) { putNull(MediaColumns.DATE_TAKEN) }
        raw(903) { putNull(MediaColumns.MIME_TYPE); put(FileColumns.MEDIA_TYPE, FileColumns.MEDIA_TYPE_VIDEO) }
        raw(904) { putNull(MediaColumns.IS_FAVORITE) }
        raw(905) { putNull(MediaColumns.DISPLAY_NAME); put(MediaColumns.RELATIVE_PATH, "Pictures/Screenshots/") }
        raw(906) { put(MediaColumns.DISPLAY_NAME, "Screenshot_x.png"); putNull(MediaColumns.RELATIVE_PATH) }
    }

    @After
    fun tearDown() = db.close()

    @Test
    fun seededSetsHaveTheSeedCounts() = runTest {
        // + dcim/screenshots/screenshot_lower.jpg, and NULL-name and NULL-path rows 905 and 906.
        assertEquals(8 + 3, repo.query(MediaQueries.screenshots).size)
        assertEquals(3, repo.query(MediaQueries.screenRecordings).size - 1) // + the iOS RPReplay name
        assertEquals(12, repo.query(MediaQueries.chatMedia(CHAT_FOLDERS)).size)
        assertEquals(3, repo.query(MediaQueries.largeFiles(50_000_000)).size)
    }

    @Test
    fun repositoryMatchesThePredicateForEveryQuery() = runTest {
        val all = repo.query(MediaQueries.all)
        val queries = listOf(
            MediaQueries.all,
            MediaQueries.photos,
            MediaQueries.videos,
            MediaQueries.screenshots,
            MediaQueries.screenRecordings,
            MediaQueries.unfiled,
            MediaQueries.largeFiles(50_000_000),
            MediaQueries.largeFiles(0),
            MediaQueries.textPhotoCandidates(cutoffMs = 20_000),
            MediaQueries.chatMedia(CHAT_FOLDERS),
            MediaQueries.chatMedia(setOf("")),
            MediaQueries.album("pictures/50%_OFF/"),
            MediaQueries.album("Pictures/café/"),
            MediaQuery(folders = setOf("")),
            MediaQuery(require = MediaRule.Screenshot),
            MediaQuery(kind = MediaKind.Video, exclude = setOf(MediaRule.ScreenRecording), sort = MediaSort.OldestFirst),
            MediaQuery(excludeFavorites = true, sort = MediaSort.LargestFirst),
            SwipeFilter.AllMediaBefore(epochDay = 0).toQuery(ZoneOffset.UTC)!!,
        )
        queries.forEach { q -> assertEquals(q.toString(), all.filter(q::matches).sortedWith(q.sort.comparator), repo.query(q)) }
        // The NULL rows are read at all: nothing is lost before the predicate runs.
        assertEquals(library.size + 7, all.size)
    }

    private companion object {
        val CHAT_FOLDERS = setOf("Pictures/WhatsApp/", "Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Images/", "Pictures/Telegram/")
    }
}
