package com.sakshammittal.tidybyte.spike

import android.Manifest
import android.database.ContentObserver
import android.net.Uri
import android.os.SystemClock
import android.provider.MediaStore
import androidx.room.Room
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Until
import com.sakshammittal.tidybyte.app.MainActivity
import com.sakshammittal.tidybyte.app.TidyApplication
import com.sakshammittal.tidybyte.core.data.db.AssetFingerprint
import com.sakshammittal.tidybyte.core.data.db.TidyDatabase
import com.sakshammittal.tidybyte.core.data.guard.FingerprintAssetKeyGuard
import com.sakshammittal.tidybyte.core.media.NoLibraryChanges
import com.sakshammittal.tidybyte.core.media.access.AndroidAccessRepository
import com.sakshammittal.tidybyte.core.media.api.DeckDecision
import com.sakshammittal.tidybyte.core.media.api.LibraryChange
import com.sakshammittal.tidybyte.core.media.api.MediaAccess
import com.sakshammittal.tidybyte.core.media.api.MediaQueries
import com.sakshammittal.tidybyte.core.media.mutation.MediaStoreMutations
import com.sakshammittal.tidybyte.core.media.store.MediaStoreRepository
import com.sakshammittal.tidybyte.core.media.thumbnail.LruThumbnailLoader
import com.sakshammittal.tidybyte.testing.markOnboarded
import java.io.File
import java.util.Collections
import java.util.regex.Pattern
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Wave 1 QA probes (docs/SPIKES.md "Wave 1 QA"): screen recording names, SP4 deck seeding, SP5 change feed,
 * SP6 timings. Each logs to tag SPIKE; none asserts, the report reads the numbers.
 */
@RunWith(AndroidJUnit4::class)
class W1QaTest {
    private val container get() = (Spike.ctx.applicationContext as TidyApplication).container

    private fun repo(db: TidyDatabase) = MediaStoreRepository(Spike.ctx, db.moves(), NoLibraryChanges)

    /** Item 8: the real predicates on the rows the system recorder and screenshot wrote. */
    @Test
    fun names() = runBlocking {
        Spike.grantMediaRead()
        val db = Room.inMemoryDatabaseBuilder(Spike.ctx, TidyDatabase::class.java).build()
        repo(db).query(MediaQueries.all)
            .filter { it.displayName.startsWith("screen-") || it.displayName.startsWith("Screenshot_2") }
            .forEach {
                Spike.log(
                    "W1QA name ${it.displayName} path=${it.relativePath} mime=${it.mimeType} " +
                        "isScreenRecording=${MediaQueries.isScreenRecording(it)} isScreenshot=${MediaQueries.isScreenshot(it)}",
                )
            }
        db.close()
    }

    /** SP4 setup: 20 seeded Distinct photos get a fingerprint and a Keep row in deck "sp4" in the app's own db. */
    @Test
    fun sp4SeedDeck() = runBlocking {
        Spike.grantMediaRead()
        val items = container.media.query(MediaQueries.album("Pictures/TBSeed/Distinct/")).sortedBy { it.displayName }.take(20)
        assumeTrue("Distinct set missing", items.size == 20)
        val deck = container.db.deck()
        items.forEach {
            deck.record("sp4", AssetFingerprint.of(it), DeckDecision.Keep, null, it.relativePath, "sp4", System.currentTimeMillis())
        }
        items.forEach { Spike.log("W1QA sp4 seeded ${it.key} ${it.displayName}") }
    }

    /**
     * SP5: the app container's change feed, plus a test observer on the same URIs with the same overload (it replaces
     * the temporary Log.d in the monitor). The actions run as the shell user, like adb.
     */
    @Test
    fun sp5Changes() = runBlocking {
        Spike.grantMediaRead()
        val t0 = SystemClock.elapsedRealtime()
        fun t() = SystemClock.elapsedRealtime() - t0
        val raw = Collections.synchronizedList(ArrayList<Long>())
        val observer = object : ContentObserver(null) {
            override fun onChange(selfChange: Boolean, uris: Collection<Uri>, flags: Int) {
                raw += t()
                Spike.log("W1QA sp5 onChange t=${t()} flags=$flags uris=${uris.joinToString(limit = 6)} n=${uris.size}")
            }
        }
        listOf(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, MediaStore.Video.Media.EXTERNAL_CONTENT_URI)
            .forEach { Spike.cr.registerContentObserver(it, true, observer) }
        val source = container.changes
        source.sync() // sets the known key set, so later refreshes can report removals
        val job = launch(Dispatchers.Default, start = CoroutineStart.UNDISPATCHED) {
            source.changes.collect { c: LibraryChange ->
                Spike.log(
                    "W1QA sp5 change t=${t()} epoch=${c.epoch} versionChanged=${c.versionChanged} " +
                        "removed=${c.removedKeys.sorted()} changed=${c.changedKeys.sorted().take(12)} nChanged=${c.changedKeys.size}",
                )
            }
        }
        // executeShellCommand does not run a shell: the steps live in scripts/fixtures/spike/sp5.sh;
        // push it first: adb push scripts/fixtures/spike/sp5.sh /data/local/tmp/sp5.sh
        suspend fun step(vararg args: Any) {
            Spike.log("W1QA sp5 step ${args.joinToString(" ")} t=${t()}")
            Spike.shell("sh /data/local/tmp/sp5.sh ${args.joinToString(" ")}")
            delay(3_000)
        }
        step("push3")
        val access = AndroidAccessRepository(Spike.ctx)
        val db = Room.inMemoryDatabaseBuilder(Spike.ctx, TidyDatabase::class.java).build()
        val repo = repo(db)
        val pushed = repo.query(MediaQueries.album("Pictures/TBSeed/SP5/")).sortedBy { it.displayName }
        Spike.log("W1QA sp5 pushed keys=${pushed.map { it.key }} manageMedia=${Spike.canManageMedia()} full=${access.state.value.media == MediaAccess.Full}")
        // The engine launches the request even with MANAGE_MEDIA (it returns at once), so it needs an activity.
        markOnboarded()
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            val consent = Consent(scenario)
            var n = 0
            val engine = MediaStoreMutations(
                Spike.ctx,
                access,
                { consent.run(it, "w1qa-sp5-${n++}", Answer.Allow).ok },
                db.moves(),
                FingerprintAssetKeyGuard(db.fingerprints(), repo, access),
                repo,
            )
            delay(2_000)
            Spike.log("W1QA sp5 step trash2 t=${t()}")
            val trashed = engine.trash(pushed.take(2))
            Spike.log("W1QA sp5 trash affected=${trashed.affected} declined=${trashed.declined} t=${t()}")
            delay(3_000)
            step("favorite", pushed[2].id)
            step("rm")
            step("burst10")
            step("burstfast")
            delay(2_000)
            Spike.log("W1QA sp5 raw onChange count=${raw.size}")
            // Clean up: restore the 2 trashed items, then remove the SP5 folder.
            val restored = engine.restore(trashed.restoreItems)
            Spike.log("W1QA sp5 restore affected=${restored.affected} declined=${restored.declined}")
        }
        Spike.shell("sh /data/local/tmp/sp5.sh clean")
        delay(2_000)
        job.cancel()
        Spike.cr.unregisterContentObserver(observer)
        db.close()
        Spike.log("W1QA sp5 done t=${t()}")
    }

    /** SP6 on the 25,000 library: query, items, re-map (all kept, all moved), thumbnails at 256 px. */
    @Test
    fun sp6Perf() = runBlocking {
        Spike.grantMediaRead()
        val access = AndroidAccessRepository(Spike.ctx)
        val mem = Room.inMemoryDatabaseBuilder(Spike.ctx, TidyDatabase::class.java).build()
        val repo = repo(mem)
        fun uptime() = Spike.shell("cat /proc/loadavg").trim()
        repo.count()
        lateinit var all: List<com.sakshammittal.tidybyte.core.media.api.MediaItem>
        repeat(3) { run ->
            val s = SystemClock.elapsedRealtime()
            all = repo.query(MediaQueries.all)
            Spike.log("W1QA sp6 query run=$run items=${all.size} ms=${SystemClock.elapsedRealtime() - s} load=${uptime()}")
        }
        val keys = all.shuffled(java.util.Random(6)).take(2_000).map { it.key }
        repeat(3) { run ->
            val s = SystemClock.elapsedRealtime()
            val got = repo.items(keys)
            Spike.log("W1QA sp6 items run=$run asked=${keys.size} got=${got.size} ms=${SystemClock.elapsedRealtime() - s} load=${uptime()}")
        }
        Spike.ctx.deleteDatabase("sp6.db")
        val disk = Room.databaseBuilder(Spike.ctx, TidyDatabase::class.java, "sp6.db").build()
        val guard = FingerprintAssetKeyGuard(disk.fingerprints(), repo, access)
        val prints = all.map { AssetFingerprint.of(it) }
        disk.fingerprints().upsert(prints)
        repeat(3) { run ->
            val s = SystemClock.elapsedRealtime()
            val r = guard.onVersionChanged()
            Spike.log("W1QA sp6 remap kept run=$run rows=${prints.size} remapped=${r.remapped} dropped=${r.dropped} ms=${SystemClock.elapsedRealtime() - s} load=${uptime()}")
        }
        repeat(3) { run ->
            disk.clearAllTables()
            // Same fingerprints under keys no item has: each row moves to the one item with its fingerprint.
            disk.fingerprints().upsert(prints.map { it.copy(assetKey = "${it.assetKey}9$run") })
            val s = SystemClock.elapsedRealtime()
            val r = guard.onVersionChanged()
            Spike.log("W1QA sp6 remap moved run=$run rows=${prints.size} remapped=${r.remapped} dropped=${r.dropped} ms=${SystemClock.elapsedRealtime() - s} load=${uptime()}")
        }
        disk.close()
        Spike.ctx.deleteDatabase("sp6.db")

        // Thumbnails at 256 px: first-ever, then the same loader again (LRU hit), then a new loader (empty LRU,
        // provider cache warm). Bulk files are 320 x 240; the large set is the biggest non-bulk seeded photos.
        suspend fun pass(label: String, grid: List<com.sakshammittal.tidybyte.core.media.api.MediaItem>, loader: LruThumbnailLoader) {
            var nulls = 0
            var edge = 0
            val ms = grid.map {
                val s = System.nanoTime()
                val bmp = loader.load(it, 256)
                val d = (System.nanoTime() - s) / 1e6
                if (bmp == null) nulls++ else edge = maxOf(edge, bmp.width, bmp.height)
                d
            }.sorted()
            Spike.log(
                "W1QA sp6 thumbs $label n=${ms.size} nulls=$nulls maxEdge=$edge p50=${"%.1f".format(ms[ms.size / 2])} " +
                    "p95=${"%.1f".format(ms[(ms.size * 95) / 100 - 1])} max=${"%.1f".format(ms.last())} load=${uptime()}",
            )
        }
        val bulk = all.filter { it.relativePath == "Pictures/TBSeed/Bulk/" }.sortedBy { it.displayName }.takeLast(100)
        val large = all.filter { !it.isVideo && it.relativePath.startsWith("Pictures/TBSeed/") && it.relativePath != "Pictures/TBSeed/Bulk/" }
            .sortedByDescending { it.sizeBytes }.take(100)
        Spike.log("W1QA sp6 large set n=${large.size} bytes min=${large.minOf { it.sizeBytes }} max=${large.maxOf { it.sizeBytes }}")
        for ((name, grid) in listOf("bulk" to bulk, "large" to large)) {
            val first = LruThumbnailLoader(Spike.ctx)
            pass("$name firstEver", grid, first)
            pass("$name lruHit", grid, first)
            pass("$name newLoader", grid, LruThumbnailLoader(Spike.ctx))
        }
        mem.close()
    }

    /** Item 9 on API 34: ask through the system dialog, choose "Select photos and videos", pick 3 photos. */
    @Test
    fun requestSelectedPhotos() {
        markOnboarded()
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity {
                it.requestPermissions(
                    arrayOf(
                        Manifest.permission.READ_MEDIA_IMAGES,
                        Manifest.permission.READ_MEDIA_VIDEO,
                        Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED,
                    ),
                    7,
                )
            }
            val d = Spike.device
            val select = d.wait(Until.findObject(By.textContains("Select photos")), 10_000)
            Spike.log("W1QA partial dialog button=${select?.text}")
            select?.click() ?: return
            Thread.sleep(4_000)
            val photos = d.findObjects(By.descStartsWith("Photo"))
            Spike.log("W1QA partial picker photos=${photos.size} first=${photos.firstOrNull()?.contentDescription}")
            photos.take(3).forEach {
                it.click()
                Thread.sleep(400)
            }
            d.takeScreenshot(File(Spike.outDir, "w1qa-picker.png"))
            val confirm = d.findObject(By.text(Pattern.compile("(Allow|Done|Add)\\b.*", Pattern.CASE_INSENSITIVE)))
            Spike.log("W1QA partial confirm=${confirm?.text}")
            confirm?.click()
            Thread.sleep(3_000)
            Spike.log("W1QA partial access=${AndroidAccessRepository(Spike.ctx).state.value}")
        }
    }
}
