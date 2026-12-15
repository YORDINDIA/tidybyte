package com.sakshammittal.tidybyte.feature.cleanup.chatmedia

import androidx.lifecycle.SavedStateHandle
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sakshammittal.tidybyte.core.data.api.CleanupKind
import com.sakshammittal.tidybyte.core.data.prefs.PrefKeys
import com.sakshammittal.tidybyte.core.data.prefs.Preferences
import com.sakshammittal.tidybyte.core.media.api.Album
import com.sakshammittal.tidybyte.core.media.api.MediaItem
import com.sakshammittal.tidybyte.core.media.api.MediaRepository
import com.sakshammittal.tidybyte.core.media.api.MediaQueries.DEFAULT_CHAT_BUCKETS
import com.sakshammittal.tidybyte.core.media.api.MediaQueries.chatBucket
import com.sakshammittal.tidybyte.core.media.api.MediaQueries.chatBucketName
import com.sakshammittal.tidybyte.core.media.delete.CleanupDeleteFlow
import com.sakshammittal.tidybyte.fakes.FakeAccessRepository
import com.sakshammittal.tidybyte.fakes.FakeCleanupLedger
import com.sakshammittal.tidybyte.fakes.FakeMediaMutations
import com.sakshammittal.tidybyte.fakes.FakeMediaRepository
import com.sakshammittal.tidybyte.fakes.mediaItem
import com.sakshammittal.tidybyte.fakes.testPreferences
import com.sakshammittal.tidybyte.feature.cleanup.common.ItemSort
import com.sakshammittal.tidybyte.feature.cleanup.common.MediaFilter
import com.sakshammittal.tidybyte.feature.cleanup.common.afterProcessDeath
import com.sakshammittal.tidybyte.feature.cleanup.common.confirmDelete
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith

/** AND-32: the chat bucket rule (PRD §3.2) and the Chat Media ViewModel. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class ChatBucketTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val main = UnconfinedTestDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + main)
    private val prefsScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Before
    fun setUp() = Dispatchers.setMain(main)

    @After
    fun tearDown() {
        scope.cancel()
        prefsScope.cancel()
        Dispatchers.resetMain()
    }

    private fun bucket(path: String, entries: Collection<String> = DEFAULT_CHAT_BUCKETS) =
        chatBucket(mediaItem(1, relativePath = path), entries)

    // The rule

    /** Each PRD bucket matches by its folder, at the top of the storage or deep in an app's media folder. */
    @Test
    fun eachDefaultBucket() {
        assertEquals(16, DEFAULT_CHAT_BUCKETS.size)
        DEFAULT_CHAT_BUCKETS.forEach { entry ->
            assertEquals(entry, bucket("Pictures/$entry/"))
            assertEquals(entry, bucket("Android/media/com.example/App/Media/$entry/"))
            // BUCKET_DISPLAY_NAME alone, for a row with no RELATIVE_PATH.
            assertEquals(entry, chatBucket("", entry, DEFAULT_CHAT_BUCKETS))
        }
    }

    /** WhatsApp and Telegram come last: their own folders match, and a specific bucket still wins inside them. */
    @Test
    fun appFoldersMatchAfterTheSpecificBuckets() {
        assertEquals("WhatsApp", chatBucket("Pictures/WhatsApp/", "WhatsApp", DEFAULT_CHAT_BUCKETS))
        assertEquals("Telegram", chatBucket("Pictures/Telegram/", "Telegram", DEFAULT_CHAT_BUCKETS))
        val images = "Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Images/"
        assertEquals("WhatsApp Images", chatBucket(images, "WhatsApp Images", DEFAULT_CHAT_BUCKETS))
        assertEquals("WhatsApp Images", chatBucket("${images}Sent/", "Sent", DEFAULT_CHAT_BUCKETS))
        assertEquals("Telegram Video", chatBucket("Telegram/Telegram Video/", "Telegram Video", DEFAULT_CHAT_BUCKETS))
    }

    @Test
    fun caseIsIgnored() {
        assertEquals("WhatsApp Images", bucket("android/media/com.whatsapp/whatsapp/media/WHATSAPP IMAGES/"))
        assertEquals("LINE", bucket("Pictures/line/"))
        assertEquals("Pictures/Telegram/", bucket("pictures/telegram/", setOf("Pictures/Telegram/")))
    }

    /** A subfolder such as `Sent/` or `Private/` belongs to its bucket. */
    @Test
    fun subfolders() {
        assertEquals("WhatsApp Images", bucket("Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Images/Sent/"))
        assertEquals("WhatsApp Video", bucket("WhatsApp/Media/WhatsApp Video/Private/"))
        assertEquals("Pictures/WhatsApp/", bucket("Pictures/WhatsApp/Sent/", setOf("Pictures/WhatsApp/")))
    }

    /** A bucket name matches whole folder names only. */
    @Test
    fun wholeFolderNamesOnly() {
        assertNull("LINE is not Online", bucket("Pictures/Online/"))
        assertNull(bucket("Pictures/LINE Stickers/"))
        assertNull(bucket("Pictures/MySignal/"))
        assertEquals("WhatsApp Business Video", bucket("Android/media/com.whatsapp.w4b/WhatsApp Business/Media/WhatsApp Business Video/"))
        assertNull(bucket("DCIM/Camera/"))
        // A RELATIVE_PATH entry matches from the start of the path.
        assertNull(bucket("Pictures/WhatsAppBackup/", setOf("Pictures/WhatsApp/")))
        assertNull(bucket("DCIM/Pictures/WhatsApp/", setOf("Pictures/WhatsApp/")))
        assertNull(bucket("Pictures/WhatsApp/", setOf("", "/")))
        // A one-folder RELATIVE_PATH is a path too, not a bucket name: `Download/` is not `Pictures/Download/`.
        assertNull(chatBucket("Pictures/Download/", "Download", setOf("Download/")))
        assertEquals("Download/", chatBucket("Download/", "Download", setOf("Download/")))
        assertEquals("Download/", chatBucket("Download/Sub/", "Sub", setOf("Download/")))
    }

    @Test
    fun bucketNames() {
        assertEquals("WhatsApp Images", chatBucketName("WhatsApp Images"))
        assertEquals("Telegram", chatBucketName("Pictures/Telegram/"))
    }

    // The ViewModel

    private val access = FakeAccessRepository()
    private val mutations = FakeMediaMutations()
    private val ledger = FakeCleanupLedger()
    private val preferences: Preferences by lazy { testPreferences(tmp.root, prefsScope) }

    private val whatsapp = "Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Images/"

    /** 1-2 WhatsApp Images (2 in Sent/), 3 a WhatsApp video, 4 Telegram Images, 5 in Pictures/Discord/, 6 a camera photo. */
    private val library = listOf(
        mediaItem(1, relativePath = whatsapp, sizeBytes = 3_000_000),
        mediaItem(2, relativePath = "${whatsapp}Sent/", sizeBytes = 1_000_000),
        mediaItem(3, displayName = "VID-1.mp4", relativePath = "Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Video/", mimeType = "video/mp4", sizeBytes = 9_000_000),
        mediaItem(4, relativePath = "Telegram/Telegram Images/", sizeBytes = 2_000_000),
        mediaItem(5, relativePath = "Pictures/Discord/", sizeBytes = 500_000),
        mediaItem(6),
    )
    private val media = FakeMediaRepository(library)
    private val flow = CleanupDeleteFlow(media, access, mutations, ledger)

    private fun viewModel(handle: SavedStateHandle = SavedStateHandle()) =
        ChatMediaViewModel(handle, media, flow, scope, preferences).also { vm -> until { vm.visible.value != null } }

    private fun ChatMediaViewModel.shown() = visible.value!!.map { it.id }

    /** `visible` is a `stateIn` on the ViewModel scope: a setter shows up after the next emission, not at once. */
    private fun ChatMediaViewModel.awaitShown(expected: List<Long>) {
        runCatching { until { shown() == expected } }
        assertEquals(expected, shown())
    }

    private fun until(check: () -> Boolean) {
        val end = System.currentTimeMillis() + 5_000
        while (!check()) {
            check(System.currentTimeMillis() < end) { "Timed out" }
            Thread.sleep(5)
        }
    }

    /** chatAlbumIDs unset = the PRD defaults; the files group by bucket in list order; Largest first. */
    @Test
    fun albumReadFailureKeepsTheOriginalSelectionUntilRetry() {
        var fail = true
        val provider = object : MediaRepository by media {
            override suspend fun albums(): List<Album> {
                if (fail) error("Could not read albums")
                return media.albums()
            }
        }
        val vm = ChatMediaViewModel(SavedStateHandle(), provider, flow, scope, preferences)
        until { vm.visible.value != null }
        vm.openAlbums()
        until { vm.albumReadFailed.value }
        assertNull(vm.albumsDraft.value)
        vm.saveAlbums()
        fail = false
        vm.openAlbums()
        until { vm.albumsDraft.value != null }
        assertEquals(false, vm.albumReadFailed.value)
        assertEquals(true, "Telegram/Telegram Images/" in vm.albumsDraft.value!!)
    }

    @Test
    fun nullIsTheDefaultsAndFilesGroupByBucket() {
        val vm = viewModel()
        vm.awaitShown(listOf(3L, 1L, 4L, 2L))
        val buckets = listOf("WhatsApp Images" to 2, "WhatsApp Video" to 1, "Telegram Images" to 1)
        runCatching { until { vm.buckets.value == buckets } }
        assertEquals(buckets, vm.buckets.value)
        vm.setBucket("WhatsApp Images")
        vm.awaitShown(listOf(1L, 2L))
        vm.setBucket(null)
        until { vm.shown().size == 4 }
    }

    /** The media filter, and Longest falls back to Largest when only photos show. */
    @Test
    fun mediaFilterAndSort() {
        val vm = viewModel()
        vm.setFilter(MediaFilter.Videos)
        vm.awaitShown(listOf(3L))
        vm.setSort(ItemSort.Longest)
        vm.setFilter(MediaFilter.Photos)
        assertEquals(ItemSort.Largest, vm.sort.value)
        vm.awaitShown(listOf(1L, 4L, 2L))
    }

    /** A user list replaces the defaults; an empty list chooses nothing; the list reruns the query each time. */
    @Test
    fun theUserListReplacesTheDefaults() {
        val vm = viewModel()
        runBlocking { preferences.set(PrefKeys.chatAlbumIDs, setOf("Pictures/Discord/", whatsapp)) }
        until { vm.shown() == listOf(1L, 2L, 5L) }
        assertEquals(listOf("Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Images/" to 2, "Pictures/Discord/" to 1), vm.buckets.value)
        runBlocking { preferences.set(PrefKeys.chatAlbumIDs, emptySet()) }
        until { vm.shown().isEmpty() }
        assertEquals(emptyList<Pair<String, Int>>(), vm.buckets.value)
        assertEquals(emptyList<MediaItem>(), vm.items.value)
        runBlocking { preferences.set(PrefKeys.chatAlbumIDs, null) }
        until { vm.shown().size == 4 }
    }

    /** The Albums dialog: it opens with the folders that hold chat media checked; Done saves the checked paths. */
    @Test
    fun albumsDialogSavesTheCheckedFolders() {
        val vm = viewModel()
        vm.openAlbums()
        until { vm.albumsDraft.value != null }
        assertEquals(library.map { it.relativePath }.toSet(), vm.albums.value!!.map { it.relativePath }.toSet())
        assertEquals(setOf(whatsapp, "${whatsapp}Sent/", "Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Video/", "Telegram/Telegram Images/"), vm.albumsDraft.value!!.toSet())
        vm.toggleAlbum("Telegram/Telegram Images/")
        vm.toggleAlbum("Pictures/Discord/")
        vm.cancelAlbums()
        assertNull(vm.albumsDraft.value)
        assertEquals(null, runBlocking { preferences.get(PrefKeys.chatAlbumIDs) })

        vm.openAlbums()
        until { vm.albumsDraft.value != null }
        vm.toggleAlbum("Telegram/Telegram Images/")
        vm.toggleAlbum("Pictures/Discord/")
        vm.setBucket("WhatsApp Video")
        vm.saveAlbums()
        until { vm.shown() == listOf(3L, 1L, 2L, 5L) }
        assertNull(vm.bucket.value)
        assertEquals(
            setOf(whatsapp, "${whatsapp}Sent/", "Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Video/", "Pictures/Discord/"),
            runBlocking { preferences.get(PrefKeys.chatAlbumIDs) },
        )
    }

    /** A delete credits Chat Media and updates the badge; an emptied bucket falls back to All albums. */
    @Test
    fun deleteCreditsChatMediaAndAnEmptyBucketShowsAll() {
        val vm = viewModel()
        vm.setBucket("Telegram Images")
        vm.confirmDelete(listOf(library[3]))
        assertEquals(listOf(CleanupKind.ChatMedia to 1), ledger.events.value.map { it.kind to it.itemCount })
        assertNull(vm.bucket.value)
        assertEquals(listOf(3L, 1L, 2L), vm.shown())
    }

    /** SAFE-13: the bucket, filter, sort, marks and the open dialog survive a process death. */
    @Test
    fun safe13_stateSurvivesRecreation() {
        val handle = SavedStateHandle()
        val first = viewModel(handle)
        first.setBucket("WhatsApp Images")
        first.setFilter(MediaFilter.Photos)
        first.setSort(ItemSort.Newest)
        first.toggle(mediaItem(2))
        first.openAlbums()
        until { first.albumsDraft.value != null }
        first.toggleAlbum("Pictures/Discord/")
        val second = viewModel(afterProcessDeath(handle))
        assertEquals("WhatsApp Images", second.bucket.value)
        assertEquals(MediaFilter.Photos, second.filter.value)
        assertEquals(ItemSort.Newest, second.sort.value)
        assertEquals(setOf(mediaItem(2).key), second.selection.value.keys)
        assertEquals(listOf(2L, 1L), second.shown())
        assertEquals(true, "Pictures/Discord/" in second.albumsDraft.value!!)
        until { !second.albums.value.isNullOrEmpty() }
    }

    /** After a process death the open Albums dialog waits for its folders; it never says there are none while it reads. */
    @Test
    fun aRestoredAlbumsDialogIsLoadingNotEmpty() {
        val handle = SavedStateHandle()
        val first = viewModel(handle)
        first.openAlbums()
        until { first.albumsDraft.value != null }
        val gate = CompletableDeferred<Unit>()
        val slow = object : MediaRepository by media {
            override suspend fun albums() = gate.await().let { media.albums() }
        }
        val second = ChatMediaViewModel(afterProcessDeath(handle), slow, flow, scope, preferences)
        assertNull(second.albums.value)
        gate.complete(Unit)
        until { !second.albums.value.isNullOrEmpty() }
        second.cancelAlbums()
        assertNull(second.albums.value)
    }
}
