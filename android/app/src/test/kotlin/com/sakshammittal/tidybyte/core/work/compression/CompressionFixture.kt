package com.sakshammittal.tidybyte.core.work.compression

import android.Manifest
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Color
import android.provider.MediaStore.MediaColumns
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.sakshammittal.tidybyte.core.data.db.CompressionMediaType
import com.sakshammittal.tidybyte.core.data.db.CompressionRecord
import com.sakshammittal.tidybyte.core.data.db.TidyDatabase
import com.sakshammittal.tidybyte.core.data.guard.FingerprintAssetKeyGuard
import com.sakshammittal.tidybyte.core.data.journal.CompressionJournal
import com.sakshammittal.tidybyte.core.media.api.MediaItem
import com.sakshammittal.tidybyte.core.media.store.MediaStoreRepository
import com.sakshammittal.tidybyte.core.media.write.MediaWriter
import com.sakshammittal.tidybyte.fakes.FakeAccessRepository
import com.sakshammittal.tidybyte.fakes.FakeMediaMutations
import com.sakshammittal.tidybyte.fakes.FakeMediaRepository
import com.sakshammittal.tidybyte.fakes.FakeMediaStore
import com.sakshammittal.tidybyte.fakes.mediaItem
import java.io.ByteArrayOutputStream
import java.io.File
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeout
import org.robolectric.Shadows.shadowOf

/** Stands for a process death: no `catch (e: Exception)` in the app stops it, so no cleanup runs after it. */
class Kill : Error("process killed")

/** A JPEG of [side] x [side] px: about 1 KB at 40 px, so any default 1 MB original is bigger. */
fun jpegBytes(side: Int): ByteArray = ByteArrayOutputStream().also {
    Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.GRAY) }.compress(Bitmap.CompressFormat.JPEG, 90, it)
}.toByteArray()

/**
 * Writes [bytes] for every item and records the order. [onEncode] runs first; throw [Kill] from it to crash, or
 * suspend in it to hold the encode. [skip] keys return null: nothing to save.
 */
class FakeEncoder(
    private val bytes: ByteArray = jpegBytes(40),
    private val skip: Set<String> = emptySet(),
    var onEncode: suspend (MediaItem) -> Unit = {},
) : Encoder {
    val order = mutableListOf<String>()
    override val mediaType = CompressionMediaType.Photo

    override fun preset(item: MediaItem) = "preset-${item.id}"

    override suspend fun encode(original: MediaItem, out: File): EncodeResult? {
        onEncode(original)
        order += original.key
        if (original.key in skip) return null
        out.writeBytes(bytes)
        return EncodeResult("image/jpeg")
    }
}

/**
 * The engine on the Robolectric MediaStore: a writable [FakeMediaStore] under the real repository, writer, journal
 * and key guard on an in-memory Room database. The trash of [mutations] sets `IS_TRASHED`, as the system does
 * after a consent. Each [runner] is a new process on the same database and library.
 */
class CompressionFixture {
    val app: Application = ApplicationProvider.getApplicationContext()
    val db: TidyDatabase = Room.inMemoryDatabaseBuilder(app, TidyDatabase::class.java).build()
    val store = FakeMediaStore.install().apply { writable = true }
    val access = FakeAccessRepository()
    val repo = MediaStoreRepository(app, db.moves(), FakeMediaRepository()) { setOf("external_primary") }
    val journal = CompressionJournal(db.compression(), db.fingerprints(), repo, access)
    val mutations = FakeMediaMutations().apply {
        affected = { keys -> store.set(keys, MediaColumns.IS_TRASHED, 1); keys }
    }
    val visible = MutableStateFlow(true)
    var freeBytes = Long.MAX_VALUE
    var workerStarts = 0

    /** What escaped the batch coroutine: a [Kill] when a test crashed it. */
    var died: Throwable? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + CoroutineExceptionHandler { _, e -> died = e })

    init {
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_MEDIA_LOCATION)
    }

    fun runner(cacheDir: File = app.cacheDir, enabled: Boolean = true) = CompressionRunner(
        cacheDir, journal, db.compression(), MediaWriter(app), repo,
        FingerprintAssetKeyGuard(db.fingerprints(), repo, access), mutations, access, visible, { freeBytes }, scope,
        enabled = { enabled },
    ) { workerStarts++ }

    /** Adds [items] to the library with real JPEG bytes, and returns them as the repository reads them. */
    suspend fun seed(vararg items: MediaItem): List<MediaItem> {
        store.add(*items)
        items.forEach { item -> store.files[item.key] = kotlin.io.path.createTempFile().toFile().apply { writeBytes(jpegBytes(200)) } }
        val read = repo.items(items.map { it.key })
        return items.map { read.getValue(it.key) }
    }

    fun photo(id: Long, sizeBytes: Long = 1_000_000, favorite: Boolean = false) =
        mediaItem(id, sizeBytes = sizeBytes, isFavorite = favorite, dateTakenMs = 1_600_000_000_000 + id)

    /** Waits until the batch or retry is over: `Done` is set after the lock is free, also after a [Kill]. */
    suspend fun settle(runner: CompressionRunner) = withTimeout(20_000) {
        runner.progress.first { it.phase == CompressionProgress.Phase.Done }
    }

    /** Waits for the [Kill] that a test threw to reach the scope. */
    suspend fun awaitDeath() = withTimeout(20_000) {
        while (died == null) delay(10)
        check(died is Kill) { "Not a test kill: $died" }
    }

    suspend fun rows(): List<CompressionRecord> = db.compression().history().first().sortedBy { it.id }

    /** `IS_TRASHED` of [key], or null when the row is gone. */
    fun trashed(key: String): Int? = store.flag(key, MediaColumns.IS_TRASHED)

    fun close() {
        scope.cancel()
        db.close()
    }
}
