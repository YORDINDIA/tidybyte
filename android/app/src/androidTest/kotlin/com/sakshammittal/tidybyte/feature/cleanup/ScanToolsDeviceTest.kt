package com.sakshammittal.tidybyte.feature.cleanup

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sakshammittal.tidybyte.core.analysis.DefaultAnalysisEngine
import com.sakshammittal.tidybyte.core.data.api.ScanRun
import com.sakshammittal.tidybyte.core.data.db.TidyDatabase
import com.sakshammittal.tidybyte.core.media.NoLibraryChanges
import com.sakshammittal.tidybyte.core.analysis.ml.PhotoCategory
import com.sakshammittal.tidybyte.core.media.api.BlurSensitivity
import com.sakshammittal.tidybyte.core.media.api.CategorySensitivity
import com.sakshammittal.tidybyte.core.media.api.MediaQueries
import com.sakshammittal.tidybyte.core.media.api.MediaQueries.DEFAULT_CHAT_BUCKETS
import com.sakshammittal.tidybyte.core.media.api.MediaQueries.chatBucket
import com.sakshammittal.tidybyte.core.media.store.MediaStoreRepository
import com.sakshammittal.tidybyte.core.media.thumbnail.LruThumbnailLoader
import com.sakshammittal.tidybyte.feature.cleanup.blurry.BlurryScanner
import com.sakshammittal.tidybyte.feature.cleanup.blurry.BlurryTab
import com.sakshammittal.tidybyte.feature.cleanup.similar.SimilarScanner
import com.sakshammittal.tidybyte.feature.cleanup.smartcategories.SmartCategoriesScanner
import com.sakshammittal.tidybyte.spike.Spike
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * AND-24, AND-25, AND-31 and AND-32 on a device with the `seed.py` sets: the real MediaStore repository,
 * `DefaultAnalysisEngine` and thumbnail loader. Similar groups the near-duplicate variants (1 minute apart) at a 60 s
 * window and none at the default 5 s. Blurry puts each `TBSeed/Blurry`, `Dark` and `Overexposed` photo in its tab at
 * Medium. Smart Categories puts the `text` set in Documents and `face_01` in Selfies. Chat Media groups the `chat`
 * set by bucket. Skips on a device without the fixtures. Logcat tag SPIKE prints each group and each measure.
 */
@RunWith(AndroidJUnit4::class)
class ScanToolsDeviceTest {
    private val db = Room.inMemoryDatabaseBuilder(Spike.ctx, TidyDatabase::class.java).build()
    private val media = MediaStoreRepository(Spike.ctx, db.moves(), NoLibraryChanges)
    private val thumbnails = LruThumbnailLoader(Spike.ctx)

    /** A run with no checkpoint, as on a first scan. */
    private class FirstRun<C> : ScanRun<C> {
        override val resumeFrom: C? = null

        override suspend fun progress(fraction: Float) = Unit

        override suspend fun checkpoint(state: C) = Unit

        override fun recordCount(count: Int) = Unit
    }

    @After
    fun tearDown() = db.close()

    @Test
    fun similarGroupsTheNearVariantsInsideTheWindowOnly() = runBlocking {
        Spike.grantMediaRead()
        val prefixes = setOf("Pictures/TBSeed/NearDuplicates/", "Pictures/TBSeed/Distinct/")
        val photos = media.query(MediaQueries.photos.copy(pathPrefixes = prefixes))
        assumeTrue("seed.py near and distinct sets missing", photos.map { it.relativePath }.toSet().size == 2)
        val engine = DefaultAnalysisEngine(Spike.ctx)
        val (wide, narrow) = try {
            val scanner = SimilarScanner.of(engine, thumbnails)
            scanner.scan(FirstRun(), 60.0, photos) to scanner.scan(FirstRun(), 5.0, photos)
        } finally {
            engine.close()
        }
        wide.groups.forEach { Spike.log("W4B similar ${it.reason} keeper=${it.group.keeperKey} ${it.group.items.map { item -> item.displayName }}") }
        Spike.log("W4B similar groups=${wide.groups.size} skipped=${wide.skipped}")

        // near_<b>_<variant>.jpg: each base groups at least 3 of its 5 variants; no group mixes two pictures or a distinct photo.
        fun base(name: String) = if (name.startsWith("near_")) name.split('_').take(2).joinToString("_") else name
        val groups = wide.groups.map { group -> group.group.items.map { it.displayName } }
        groups.forEach { names -> assertEquals("mixed group $names", 1, names.map(::base).toSet().size) }
        assertTrue("a distinct photo was grouped", groups.flatten().none { it.startsWith("distinct_") })
        for (b in 0 until 12) {
            val base = "near_%02d".format(b)
            val largest = groups.filter { base(it.first()) == base }.maxOfOrNull { it.size } ?: 0
            assertTrue("$base groups $largest of 5 variants", largest >= 3)
        }
        // Every group names its keeper and a reason for it.
        wide.groups.forEach { assertTrue(it.group.keeperKey in it.group.items.map { item -> item.key }) }
        assertEquals(0, wide.skipped)
        // The variants are 60 s apart: the default 5 s window finds nothing.
        assertEquals(emptyList<Any>(), narrow.groups)
    }

    @Test
    fun blurryDarkAndOverexposedLandInTheirTabsAtMedium() = runBlocking {
        Spike.grantMediaRead()
        val folders = mapOf(
            "Pictures/TBSeed/Blurry/" to BlurryTab.Blurry,
            "Pictures/TBSeed/Dark/" to BlurryTab.TooDark,
            "Pictures/TBSeed/Overexposed/" to BlurryTab.Overexposed,
        )
        val photos = media.query(MediaQueries.photos.copy(pathPrefixes = folders.keys))
        assumeTrue("seed.py quality set missing", photos.map { it.relativePath }.toSet().size == 3)
        val result = BlurryScanner.of(thumbnails).scan(FirstRun(), BlurSensitivity.Medium, photos)
        result.photos.forEach { Spike.log("W4B blurry ${it.item.displayName} variance=${it.variance} luma=${it.luminance} tabs=${it.tabs(BlurSensitivity.Medium)}") }

        val flagged = result.photos.associateBy { it.item.key }
        for (photo in photos) {
            val tab = folders.getValue(photo.relativePath)
            val tabs = flagged[photo.key]?.tabs(BlurSensitivity.Medium).orEmpty()
            assertTrue("${photo.displayName} is in $tabs, not $tab", tab in tabs)
        }
        assertEquals(18, photos.size)
        assertEquals(0, result.screenshots)
        assertEquals(0, result.unreadable)
    }

    @Test
    fun smartCategoriesPutTheTextSetInDocumentsAndThePortraitInSelfies() = runBlocking {
        Spike.grantMediaRead()
        val folders = mapOf(
            "Pictures/TBSeed/Text/" to PhotoCategory.Documents,
            "Pictures/TBSeed/Faces/" to PhotoCategory.Selfies,
        )
        val photos = media.query(MediaQueries.photos.copy(pathPrefixes = folders.keys))
        assumeTrue("seed.py text and faces sets missing", photos.map { it.relativePath }.toSet().size == 2)
        val engine = DefaultAnalysisEngine(Spike.ctx)
        val result = try {
            SmartCategoriesScanner.of(engine, thumbnails).scan(FirstRun(), CategorySensitivity.Balanced, photos)
        } finally {
            engine.close()
        }
        result.photos.forEach { Spike.log("W5D smart ${it.item.displayName} categories=${it.categories} labels=${it.labels}") }

        val found = result.photos.associateBy { it.item.id }
        // face_02 is two people at about 5 % of the frame each, under SELFIE_FACE_FRACTION: only face_01 must be a selfie.
        for (photo in photos.filter { it.displayName != "face_02.jpg" }) {
            val category = folders.getValue(photo.relativePath)
            val categories = found[photo.id]?.categories.orEmpty()
            assertTrue("${photo.displayName} is in $categories, not $category", category in categories)
        }
        assertEquals(9, photos.size)
        assertEquals(0, result.skipped)
    }

    @Test
    fun chatMediaGroupsTheChatSetByBucket() = runBlocking {
        Spike.grantMediaRead()
        val whatsappImages = "Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Images/"
        val folders = listOf("Pictures/WhatsApp/", whatsappImages, "Pictures/Telegram/")
        val photos = media.query(MediaQueries.photos.copy(pathPrefixes = folders.toSet()))
        assumeTrue("seed.py chat set missing", photos.map { it.relativePath }.toSet().size == 3)
        photos.forEach { Spike.log("W5D chat ${it.relativePath}${it.displayName} bucket=${it.bucketName} default=${chatBucket(it, DEFAULT_CHAT_BUCKETS)}") }

        // The defaults: each seed folder is its own bucket (by BUCKET_DISPLAY_NAME and by folder name), and the
        // WhatsApp Images folder stays "WhatsApp Images", not "WhatsApp".
        val byDefault = photos.groupBy { chatBucket(it, DEFAULT_CHAT_BUCKETS) }
        assertEquals(
            mapOf("WhatsApp" to setOf("Pictures/WhatsApp/"), "WhatsApp Images" to setOf(whatsappImages), "Telegram" to setOf("Pictures/Telegram/")),
            byDefault.mapValues { (_, items) -> items.map { it.relativePath }.toSet() },
        )
        byDefault.forEach { (bucket, items) -> assertTrue("$bucket holds ${items.size}", items.size >= 4) }

        // The three folders as `chatAlbumIDs`: one group per folder, each with its own files only.
        val byFolder = photos.groupBy { chatBucket(it, folders) }
        assertEquals(folders.toSet(), byFolder.keys)
        byFolder.forEach { (folder, items) ->
            assertTrue("$folder holds ${items.size}", items.size >= 4)
            assertTrue(items.all { it.relativePath == folder })
        }
    }
}
