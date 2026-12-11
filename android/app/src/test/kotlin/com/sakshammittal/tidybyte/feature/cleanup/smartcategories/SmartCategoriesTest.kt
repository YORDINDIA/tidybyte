package com.sakshammittal.tidybyte.feature.cleanup.smartcategories

import android.graphics.Bitmap
import androidx.lifecycle.SavedStateHandle
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sakshammittal.tidybyte.R
import com.sakshammittal.tidybyte.app.navigation.IdHandoff
import com.sakshammittal.tidybyte.core.analysis.api.FaceSummary
import com.sakshammittal.tidybyte.core.analysis.api.TextAmount
import com.sakshammittal.tidybyte.core.analysis.ml.ContentSignals
import com.sakshammittal.tidybyte.core.analysis.ml.PhotoCategory
import com.sakshammittal.tidybyte.core.analysis.ml.PhotoCategory.Documents
import com.sakshammittal.tidybyte.core.analysis.ml.PhotoCategory.Food
import com.sakshammittal.tidybyte.core.analysis.ml.PhotoCategory.Memes
import com.sakshammittal.tidybyte.core.analysis.ml.PhotoCategory.Nature
import com.sakshammittal.tidybyte.core.analysis.ml.PhotoCategory.Other
import com.sakshammittal.tidybyte.core.analysis.ml.PhotoCategory.Pets
import com.sakshammittal.tidybyte.core.analysis.ml.PhotoCategory.SavedFromApps
import com.sakshammittal.tidybyte.core.analysis.ml.PhotoCategory.Selfies
import com.sakshammittal.tidybyte.core.analysis.quality.KeywordQuery
import com.sakshammittal.tidybyte.core.data.api.CleanupKind
import com.sakshammittal.tidybyte.core.data.prefs.PrefKeys
import com.sakshammittal.tidybyte.core.data.prefs.Preferences
import com.sakshammittal.tidybyte.core.media.api.AccessState
import com.sakshammittal.tidybyte.core.media.api.CategorySensitivity
import com.sakshammittal.tidybyte.core.media.api.CategorySensitivity.Balanced
import com.sakshammittal.tidybyte.core.media.api.CategorySensitivity.Broad
import com.sakshammittal.tidybyte.core.media.api.CategorySensitivity.Strict
import com.sakshammittal.tidybyte.core.media.api.CleanupTool
import com.sakshammittal.tidybyte.core.media.api.MediaAccess
import com.sakshammittal.tidybyte.core.media.api.MediaItem
import com.sakshammittal.tidybyte.core.media.api.SwipeFilter
import com.sakshammittal.tidybyte.core.media.api.ThumbnailLoader
import com.sakshammittal.tidybyte.core.media.delete.CleanupDeleteFlow
import com.sakshammittal.tidybyte.fakes.FakeAccessRepository
import com.sakshammittal.tidybyte.fakes.FakeAnalysisEngine
import com.sakshammittal.tidybyte.fakes.FakeCleanupLedger
import com.sakshammittal.tidybyte.fakes.FakeMediaMutations
import com.sakshammittal.tidybyte.fakes.FakeMediaRepository
import com.sakshammittal.tidybyte.fakes.FakeScanRepository
import com.sakshammittal.tidybyte.fakes.FakeScanRun
import com.sakshammittal.tidybyte.fakes.FakeThumbnailLoader
import com.sakshammittal.tidybyte.fakes.mediaItem
import com.sakshammittal.tidybyte.fakes.testPreferences
import com.sakshammittal.tidybyte.feature.cleanup.common.ItemSort
import com.sakshammittal.tidybyte.feature.cleanup.common.afterProcessDeath
import com.sakshammittal.tidybyte.feature.cleanup.common.confirmDelete
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith

/** AND-31: the Smart Categories scan (PRD §3.2, iOS `PhotoCategorizationService`), its search and its ViewModel. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class SmartCategoriesTest {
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

    // The rules, through the real analysis wiring (`SmartCategoriesScanner.of`)

    private val edges = mutableListOf<Int>()

    /** The categories of [item] when the engine sees [labels], [coverage] and a face of [face]. */
    private fun categories(
        labels: Map<String, Float> = emptyMap(),
        coverage: Float = 0f,
        face: Float = 0f,
        sensitivity: CategorySensitivity = Balanced,
        item: MediaItem = mediaItem(1),
    ): CategorizedPhoto = scanOne(labels, coverage, face, sensitivity, item, textSucceeded = true).photos.single()

    private fun scanOne(
        labels: Map<String, Float>,
        coverage: Float,
        face: Float,
        sensitivity: CategorySensitivity,
        item: MediaItem,
        textSucceeded: Boolean,
    ): SmartResult {
        val engine = FakeAnalysisEngine().apply {
            labelMap = { labels }
            textAmount = { TextAmount(0, 0, coverage, succeeded = textSucceeded) }
            faceSummary = { FaceSummary(if (face > 0f) 1 else 0, face, null) }
        }
        val loader = object : ThumbnailLoader by FakeThumbnailLoader() {
            override suspend fun decodeForAnalysis(item: MediaItem, maxEdgePx: Int): Bitmap {
                edges += maxEdgePx
                return Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888)
            }
        }
        return runBlocking { SmartCategoriesScanner.of(engine, loader).scan(FakeScanRun(), sensitivity, listOf(item)) }
    }

    /** A failed text recognition makes the photo unreadable, as iOS: never filed as Other, and counted as skipped. */
    @Test
    fun aFailedTextRecognitionIsUnreadableNotOther() {
        val camera = scanOne(mapOf("Dog" to 0.9f), 0f, 0f, Balanced, mediaItem(1), textSucceeded = false)
        assertTrue(camera.photos.isEmpty())
        assertEquals(1, camera.skipped)
        val fromChat = scanOne(emptyMap(), 0f, 0f, Balanced, chat(2), textSucceeded = false)
        assertEquals(1, fromChat.skipped)
        val kept = fromChat.photos.single()
        assertFalse(kept.analyzed)
        assertFalse(Other in kept.categories)
    }

    /** The label floor is 0.30 Strict, 0.20 Balanced, 0.10 Broad, inclusive; a photo is decoded at 512 px. */
    @Test
    fun labelFloorEdges() {
        listOf(Strict to 0.30f, Balanced to 0.20f, Broad to 0.10f).forEach { (sensitivity, floor) ->
            assertEquals("$sensitivity at $floor", setOf(Pets), categories(mapOf("Dog" to floor), sensitivity = sensitivity).categories)
            assertEquals("$sensitivity below $floor", setOf(Other), categories(mapOf("Dog" to floor - 0.0001f), sensitivity = sensitivity).categories)
        }
        assertEquals(setOf(512), edges.toSet())
    }

    /** Text coverage 0.18 / 0.12 / 0.08, inclusive: a screenshot is a meme, any other photo a document. */
    @Test
    fun textCoverageEdges() {
        val screenshot = mediaItem(2, displayName = "Screenshot_20260101.png", relativePath = "Pictures/Screenshots/")
        listOf(Strict to 0.18f, Balanced to 0.12f, Broad to 0.08f).forEach { (sensitivity, threshold) ->
            assertEquals(setOf(Documents), categories(coverage = threshold, sensitivity = sensitivity).categories)
            assertEquals(setOf(Other), categories(coverage = threshold - 0.0001f, sensitivity = sensitivity).categories)
            assertEquals(setOf(Memes), categories(coverage = threshold, sensitivity = sensitivity, item = screenshot).categories)
        }
    }

    /** A selfie: the largest face covers 0.10 of the image or more. */
    @Test
    fun selfieEdge() {
        assertEquals(setOf(Selfies), categories(face = 0.10f).categories)
        assertEquals(setOf(Other), categories(face = 0.0999f).categories)
    }

    /** One photo can be in several categories; the labels are stored normalised, for search. */
    @Test
    fun severalCategoriesAndNormalisedLabels() {
        val photo = categories(mapOf("Dog" to 0.9f, "Fast food" to 0.8f, "Beach" to 0.5f), coverage = 0.5f, face = 0.2f)
        assertEquals(setOf(Pets, Food, Nature, Documents, Selfies), photo.categories)
        assertEquals(mapOf("dog" to 0.9f, "fast_food" to 0.8f, "beach" to 0.5f), photo.labels)
        assertTrue(photo.analyzed)
    }

    // The scan, on signals by key

    private val signals = mutableMapOf<String, ContentSignals>()
    private val calls = mutableListOf<String>()
    private val scanner = SmartCategoriesScanner { item, _ ->
        calls += item.key
        signals[item.key]
    }

    private fun scan(items: List<MediaItem>, sensitivity: CategorySensitivity = Balanced, run: FakeScanRun<SmartCheckpoint> = FakeScanRun()) =
        runBlocking { scanner.scan(run, sensitivity, items) }

    private fun analysed(item: MediaItem, labels: Map<String, Float> = emptyMap(), coverage: Float = 0f, face: Float = 0f) =
        item.also { signals[it.key] = ContentSignals(labels, coverage, face) }

    /** A chat file name and no camera rule: Saved from Apps (PRD §1.3). */
    private fun chat(id: Long) = mediaItem(id, displayName = "IMG-20260101-WA$id.jpg", relativePath = "Pictures/WhatsApp/")

    /**
     * Saved from Apps needs no image: an unreadable chat photo stays with that bucket only and is not analysed. An
     * unreadable camera photo has no bucket and is left out. Both count as skipped. Analysed with no match is Other;
     * a chat photo with no match is not Other. Videos are not scanned.
     */
    @Test
    fun savedFromAppsWithNoDecodeAndOther() {
        // Ids above the class library (1-9), which is analysed when the test class is built.
        val readableChat = analysed(chat(51))
        val unreadableChat = chat(52)
        val unreadableCamera = mediaItem(53)
        val plain = analysed(mediaItem(54))
        val video = mediaItem(55, mimeType = "video/mp4")
        val result = scan(listOf(video, plain, unreadableCamera, unreadableChat, readableChat))
        val byId = result.photos.associateBy { it.item.id }
        assertEquals(setOf(51L, 52L, 54L), byId.keys)
        assertEquals(setOf(SavedFromApps), byId.getValue(51).categories)
        assertTrue(byId.getValue(51).analyzed)
        assertEquals(setOf(SavedFromApps), byId.getValue(52).categories)
        assertFalse(byId.getValue(52).analyzed)
        assertEquals(setOf(Other), byId.getValue(54).categories)
        assertEquals(2, result.skipped)
        assertEquals(4, result.total)
        assertFalse(video.key in calls)
    }

    /** A checkpoint and a progress step every 10 photos; a resume analyses only the rest and gives the same result. */
    @Test
    fun checkpointEvery10AndResume() {
        val items = (1L..25).map { if (it % 7 == 0L) mediaItem(it) else analysed(mediaItem(it), mapOf("dog" to 0.9f)) }
        val full = FakeScanRun<SmartCheckpoint>()
        val expected = scan(items, run = full)
        assertEquals(listOf(10, 20), full.checkpoints.map { it.next })
        assertEquals(listOf(0.4f, 0.8f, 1f), full.progress)
        assertEquals(3, expected.skipped)

        val stopped = FakeScanRun<SmartCheckpoint>(stopAfter = 2)
        runCatching { scan(items, run = stopped) }.also { assertTrue(it.exceptionOrNull() is CancellationException) }
        calls.clear()
        val resumed = scan(items, run = FakeScanRun(resumeFrom = stopped.checkpoints.last()))
        assertEquals(items.sortedBy { it.key }.drop(20).map { it.key }, calls.sorted())
        assertEquals(expected, resumed)
    }

    /** W7-C bug 3: up to [SMART_PARALLEL] photos are analysed at once, and the result keeps the key order. */
    @Test
    fun analysesRunInParallelInKeyOrder() {
        var inFlight = 0
        var maxInFlight = 0
        val parallel = SmartCategoriesScanner { _, _ ->
            inFlight++
            maxInFlight = maxOf(maxInFlight, inFlight)
            delay(5)
            inFlight--
            null
        }
        val items = (1L..20).map { chat(it) }
        val result = runBlocking { parallel.scan(FakeScanRun(), Balanced, items) }
        assertEquals(SMART_PARALLEL, maxInFlight)
        assertEquals(items.sortedBy { it.key }.map { it.id }, result.photos.map { it.item.id })
    }

    /** A checkpoint of another sensitivity or another library (an edit) is not resumed. */
    @Test
    fun checkpointExpiresOnASensitivityOrLibraryChange() {
        val items = (1L..15).map { analysed(mediaItem(it)) }
        val stopped = FakeScanRun<SmartCheckpoint>(stopAfter = 1)
        runCatching { scan(items, run = stopped) }
        val checkpoint = stopped.checkpoints.single()
        calls.clear()
        scan(items, Strict, FakeScanRun(resumeFrom = checkpoint))
        assertEquals(15, calls.size)
        calls.clear()
        scan(items.map { if (it.id == 3L) it.copy(generationModified = 9) else it }, run = FakeScanRun(resumeFrom = checkpoint))
        assertEquals(15, calls.size)
        calls.clear()
        scan(items, run = FakeScanRun(resumeFrom = checkpoint))
        assertEquals(5, calls.size)
    }

    @Test
    fun invalidCheckpointRestartsInsteadOfSkippingPhotos() {
        val items = (1L..12).map { analysed(mediaItem(it)) }
        val stopped = FakeScanRun<SmartCheckpoint>(stopAfter = 1)
        runCatching { scan(items, run = stopped) }
        val checkpoint = stopped.checkpoints.single()
        val expected = scan(items)
        for (bad in listOf(checkpoint.copy(next = -1), checkpoint.copy(next = 13), checkpoint.copy(skipped = 11))) {
            calls.clear()
            assertEquals(expected, scan(items, run = FakeScanRun(resumeFrom = bad)))
            assertEquals(12, calls.size)
        }
    }

    @Test
    fun completeWarmScanUsesNoNewAnalysisAndEditEpochOrPartialAccessInvalidatesIt() = runBlocking {
        val items = (1L..20).map { analysed(mediaItem(it), mapOf("dog" to 0.9f)) }
        val first = scanner.scan(FakeScanRun(), Balanced, items, fullAccessEpoch = 8)
        assertEquals(20, calls.size)
        calls.clear()
        assertEquals(first, scanner.scan(FakeScanRun(), Balanced, items, fullAccessEpoch = 8))
        assertTrue(calls.isEmpty())

        scanner.scan(FakeScanRun(), Balanced, items, fullAccessEpoch = 9)
        assertEquals(20, calls.size)
        calls.clear()
        val edited = items.map { if (it.id == 1L) it.copy(generationModified = 2) else it }
        scanner.scan(FakeScanRun(), Balanced, edited, fullAccessEpoch = 9)
        assertEquals(20, calls.size)
        calls.clear()
        scanner.scan(FakeScanRun(), Balanced, edited)
        assertEquals(20, calls.size)
        calls.clear()
        scanner.scan(FakeScanRun(), Balanced, edited, fullAccessEpoch = 9)
        assertEquals(20, calls.size)
    }

    @Test
    fun aWarmScanRetriesAnUnreadablePhoto() = runBlocking {
        val item = mediaItem(42)
        val first = scanner.scan(FakeScanRun(), Balanced, listOf(item), fullAccessEpoch = 8)
        assertEquals(1, first.skipped)
        analysed(item, mapOf("dog" to 0.9f))
        val second = scanner.scan(FakeScanRun(), Balanced, listOf(item), fullAccessEpoch = 8)
        assertEquals(0, second.skipped)
        assertEquals(setOf(Pets), second.photos.single().categories)
    }

    // The ViewModel

    private var now = 0L
    private val scans = FakeScanRepository(scope) { ++now }
    private val access = FakeAccessRepository()
    private val mutations = FakeMediaMutations()
    private val ledger = FakeCleanupLedger()
    private val preferences: Preferences by lazy { testPreferences(tmp.root, prefsScope) }

    /**
     * 1 a dog (Pets); 2 a document; 3 a text-heavy screenshot (Memes); 4 a face on a beach with a dog (Selfies, Nature,
     * Pets); 5 nothing, with the labels w1-w9 (Other); 6 a chat photo of food (Saved from Apps, Food); 7 an unreadable
     * chat photo (Saved from Apps); 8 an unreadable camera photo (skipped); 9 a video.
     */
    private val library = listOf(
        analysed(mediaItem(1), mapOf("dog" to 0.9f)),
        analysed(mediaItem(2), coverage = 0.5f),
        analysed(mediaItem(3, displayName = "Screenshot_3.png", relativePath = "Pictures/Screenshots/"), coverage = 0.5f),
        analysed(mediaItem(4), mapOf("beach" to 0.8f, "dog" to 0.5f), face = 0.2f),
        analysed(mediaItem(5), (1..9).associate { "w$it" to 0.5f }),
        analysed(chat(6), mapOf("pizza" to 0.9f)),
        chat(7),
        mediaItem(8),
        mediaItem(9, mimeType = "video/mp4"),
    )
    private val media = FakeMediaRepository(library)
    private val flow = CleanupDeleteFlow(media, access, mutations, ledger)

    private fun viewModel(handle: SavedStateHandle = SavedStateHandle()) =
        SmartCategoriesViewModel(handle, scans, media, access, flow, scope, preferences, scanner)

    private fun scanned(handle: SavedStateHandle = SavedStateHandle()) = viewModel(handle).apply { scan() }

    private fun key(id: Long) = mediaItem(id).key

    private fun SmartCategoriesViewModel.shown() = visible.value!!.map { it.id }

    private fun until(check: () -> Boolean) {
        val end = System.currentTimeMillis() + 5_000
        while (!check()) {
            check(System.currentTimeMillis() < end) { "Timed out" }
            Thread.sleep(5)
        }
    }

    /** The chips are the categories with photos in iOS order; the first one opens; the counts and the badge are live. */
    @Test
    fun categoriesCountsAndTheFirstCategory() {
        val vm = scanned()
        assertEquals(PhotoCategory.entries, vm.categories.value)
        assertEquals(
            mapOf(Memes to 1, Documents to 1, Food to 1, Pets to 2, Nature to 1, Selfies to 1, SavedFromApps to 2, Other to 1),
            vm.counts.value,
        )
        assertEquals(Memes, vm.category.value)
        assertEquals(listOf(3L), vm.shown())
        assertEquals(2, vm.skipped.value)
        assertEquals(7, scans.counts.value[CleanupTool.SmartCategories])
        vm.setCategory(Pets)
        assertEquals(listOf(4L, 1L), vm.shown())
        vm.setSort(ItemSort.Oldest)
        assertEquals(listOf(1L, 4L), vm.shown())
    }

    /** The deck key is `smartCategory.<iOS raw value>` for each of the 8 categories, and null while a search is on. */
    @Test
    fun deckKeyPerCategoryAndNullWhileSearching() {
        assertEquals(
            listOf("memes", "documents", "food", "pets", "nature", "selfies", "savedFromApps", "other"),
            PhotoCategory.entries.map { it.rawValue },
        )
        val vm = scanned()
        PhotoCategory.entries.forEach {
            vm.setCategory(it)
            assertEquals("smartCategory.${it.rawValue}", vm.deckKey.value)
        }
        vm.search("dog")
        assertNull(vm.deckKey.value)
        // A search with no query (an unsupported word) is still a search.
        vm.search("no dog")
        assertNull(vm.deckKey.value)
        vm.search("")
        assertEquals("smartCategory.other", vm.deckKey.value)

        val handoff = IdHandoff()
        val route = smartCategoriesDeck(handoff, listOf(key(1)), null)
        assertNull(route.deckKey)
        assertEquals(listOf(key(1)), handoff.take((route.filter as SwipeFilter.Custom).handoffKey))
    }

    /** Search runs on the stored labels: no new analysis. Connector words drop; every word must match. */
    @Test
    fun searchUsesTheStoredLabels() {
        val vm = scanned()
        calls.clear()
        vm.search("dog")
        assertEquals(listOf(4L, 1L), vm.shown())
        assertEquals(R.string.using_label_search_across_scanned_photos, vm.search.value!!.message)
        vm.search("a photo of a dog on the beach")
        assertEquals(listOf(4L), vm.shown())
        assertTrue(calls.isEmpty())
    }

    /** Each unsupported word, and a `-` prefix, gives the unsupported message and no results. */
    @Test
    fun unsupportedWordsShowTheMessage() {
        val vm = scanned()
        listOf("not", "no", "without", "excluding", "except", "or").forEach { word ->
            vm.search("dog $word beach")
            assertNull(word, vm.search.value!!.query)
            assertEquals(word, R.string.these_words_do_not_form_a_supported_label_search_try_visible, vm.search.value!!.message)
            assertEquals(word, emptyList<Long>(), vm.shown())
        }
        vm.search("beach -dog")
        assertNull(vm.search.value!!.query)
        assertEquals(R.string.these_words_do_not_form_a_supported_label_search_try_visible, vm.search.value!!.message)
        // A word the scan never stored is not supported either.
        vm.search("cat")
        assertEquals(R.string.these_words_do_not_form_a_supported_label_search_try_visible, vm.search.value!!.message)
    }

    /** 300 characters pass, 301 do not; 8 words (terms) pass, 9 do not. */
    @Test
    fun searchLimits() {
        val vm = scanned()
        val longest = "dog" + " the".repeat(73) + " an a"
        assertEquals(KeywordQuery.MAX_CHARACTERS, longest.length)
        vm.search(longest)
        assertEquals(R.string.using_label_search_across_scanned_photos, vm.search.value!!.message)
        assertEquals(listOf(4L, 1L), vm.shown())
        vm.search(longest + "s")
        assertEquals(R.string.use_300_characters_or_fewer, vm.search.value!!.message)
        assertEquals(emptyList<Long>(), vm.shown())

        vm.search((1..8).joinToString(" ") { "w$it" })
        assertEquals(R.string.using_label_search_across_scanned_photos, vm.search.value!!.message)
        assertEquals(listOf(5L), vm.shown())
        vm.search((1..9).joinToString(" ") { "w$it" })
        assertEquals(R.string.these_words_do_not_form_a_supported_label_search_try_visible, vm.search.value!!.message)
        assertEquals(emptyList<Long>(), vm.shown())
    }

    /** One set of marks for all categories; a delete credits Smart Categories and leaves every category; Restore returns it. */
    @Test
    fun deleteCreditsTheLedgerAndRestoreReturnsThePhoto() {
        val vm = scanned()
        vm.setCategory(Pets)
        vm.toggle(mediaItem(4))
        vm.toggle(mediaItem(1))
        vm.setCategory(Nature)
        assertTrue(key(4) in vm.selection.value)
        vm.confirmDelete(listOf(mediaItem(4)))
        assertEquals(listOf(FakeMediaMutations.Call.Trash(setOf(key(4)))), mutations.calls.toList())
        assertEquals(listOf(CleanupKind.SmartCategories to 1), ledger.events.value.map { it.kind to it.itemCount })
        // Nature had only photo 4: the open category falls to the first with photos.
        assertFalse(Nature in vm.categories.value)
        assertEquals(Memes, vm.category.value)
        assertEquals(1, vm.counts.value[Pets])
        assertEquals(setOf(key(1)), vm.selection.value.keys)
        assertEquals(6, scans.counts.value[CleanupTool.SmartCategories])
        vm.delete.restore(vm.delete.outcome!!.notice!!)
        assertEquals(2, vm.counts.value[Pets])
        assertEquals(7, scans.counts.value[CleanupTool.SmartCategories])
    }

    /** A different setting offers a rescan; the rescan uses it; a new scan clears the search and opens the first category. */
    @Test
    fun aSensitivityChangeOffersARescanAndAScanClearsTheSearch() {
        val vm = scanned()
        vm.setCategory(Food)
        vm.search("dog")
        runBlocking { preferences.set(PrefKeys.smartCategorySensitivity, Strict.name) }
        until { vm.sensitivity.value == Strict }
        assertEquals(Balanced, vm.scannedWith.value)
        vm.scan()
        assertEquals(Strict, vm.scannedWith.value)
        assertEquals("", vm.query.value)
        assertNull(vm.search.value)
        assertEquals(Memes, vm.category.value)
    }

    /** Saved from Apps holds a fifth of the photos or more: the screen says the bucket is a file name guess (iOS D-06). */
    @Test
    fun savedFromAppsIsAGuessWhenItIsLarge() {
        val vm = scanned()
        assertFalse(vm.savedFromAppsIsAGuess.value)
        vm.setCategory(SavedFromApps)
        // 2 of 8 photos: 2 * 5 >= 8.
        assertTrue(vm.savedFromAppsIsAGuess.value)
        // The note is about the category: a search hides it.
        vm.search("dog")
        assertFalse(vm.savedFromAppsIsAGuess.value)
    }

    /** Under full access a photo deleted elsewhere leaves the result (SAFE-17); under partial access it stays. */
    @Test
    fun aPhotoDeletedElsewhereLeavesUnderFullAccessOnly() = runBlocking {
        val vm = scanned()
        vm.setCategory(Pets)
        access.current.value = AccessState(MediaAccess.Partial, canManageMedia = false, canNotify = false)
        media.emitChange(removedKeys = setOf(key(1)))
        assertEquals(listOf(4L, 1L), vm.shown())
        access.current.value = AccessState(MediaAccess.Full, canManageMedia = false, canNotify = false)
        assertEquals(listOf(4L), vm.shown())
    }

    /** SAFE-13: a ViewModel rebuilt from the same SavedStateHandle (process death) keeps the category, search, sort and marks. */
    @Test
    fun safe13_categorySearchSortAndMarksSurviveRecreation() {
        val handle = SavedStateHandle()
        val first = scanned(handle)
        first.setCategory(Pets)
        first.toggle(mediaItem(1))
        first.setSort(ItemSort.Largest)
        val restored = afterProcessDeath(handle)
        val second = viewModel(restored)
        assertEquals(Pets, second.category.value)
        assertEquals(setOf(key(1)), second.selection.value.keys)
        assertEquals(ItemSort.Largest, second.sort.value)
        second.search("beach")
        val third = viewModel(afterProcessDeath(restored))
        assertEquals("beach", third.query.value)
        assertEquals(listOf(4L), third.shown())
    }
}
