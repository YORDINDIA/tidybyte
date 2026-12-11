package com.sakshammittal.tidybyte.core.media.mutation

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.IntentSender
import android.net.Uri
import android.provider.MediaStore.MediaColumns
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sakshammittal.tidybyte.core.media.api.AccessState
import com.sakshammittal.tidybyte.core.media.api.MediaAccess
import com.sakshammittal.tidybyte.core.media.api.MediaItem
import com.sakshammittal.tidybyte.core.data.api.CleanupKind
import com.sakshammittal.tidybyte.core.media.delete.CleanupDeleteFlow
import com.sakshammittal.tidybyte.fakes.FakeAccessRepository
import com.sakshammittal.tidybyte.fakes.FakeCleanupLedger
import com.sakshammittal.tidybyte.fakes.FakeMediaRepository
import com.sakshammittal.tidybyte.fakes.FakeMediaStore
import com.sakshammittal.tidybyte.fakes.mediaItem
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TrashEngineTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private lateinit var store: FakeMediaStore
    private val access = FakeAccessRepository()
    private val system = FakeSystem()
    private lateinit var engine: MediaStoreMutations
    private var volumes = setOf("external_primary")

    /** One consent request the engine built. */
    data class Request(val kind: String, val value: Boolean, val keys: List<String>)

    /**
     * Stands in for `MediaStore.create*Request` and the consent dialog. [answer] decides each dialog (by request
     * index); on Allow, [apply] does what the system would do to the rows. Throws above 2,000 URIs, like API 36.
     */
    inner class FakeSystem : MediaRequestFactory {
        val requests = mutableListOf<Request>()
        var answer: (index: Int) -> Boolean = { true }
        var apply: (Request) -> Unit = { r ->
            when (r.kind) {
                "trash" -> store.set(r.keys, MediaColumns.IS_TRASHED, if (r.value) 1 else 0)
                "favorite" -> store.set(r.keys, MediaColumns.IS_FAVORITE, if (r.value) 1 else 0)
            }
        }
        var failOn: Int? = null

        private fun record(kind: String, value: Boolean, uris: List<Uri>): IntentSender {
            require(uris.size <= 2000) { "URI list restricted to 2000 per request" }
            check(requests.size != failOn) { "request ${requests.size} failed" }
            requests += Request(kind, value, uris.map { "${it.pathSegments[0]}:${it.lastPathSegment}" })
            return PendingIntent.getActivity(context, requests.size, Intent(), PendingIntent.FLAG_IMMUTABLE).intentSender
        }

        override fun trash(uris: List<Uri>, trashed: Boolean) = record("trash", trashed, uris)
        override fun favorite(uris: List<Uri>, favorite: Boolean) = record("favorite", favorite, uris)
        override fun write(uris: List<Uri>) = record("write", true, uris)

        suspend fun launch(@Suppress("UNUSED_PARAMETER") sender: IntentSender): Boolean {
            val index = requests.lastIndex
            if (!answer(index)) return false
            apply(requests[index])
            return true
        }
    }

    @Before
    fun setUp() {
        store = FakeMediaStore.install()
        engine = MediaStoreMutations(context, access, system::launch, { volumes }, system)
    }

    private fun library(count: Int, trashed: Boolean = false): List<MediaItem> =
        (1L..count).map { mediaItem(it) }.onEach { store.insert(store.values(it, trashed = trashed)) }

    private fun trashed(item: MediaItem) = store.flag(item.key, MediaColumns.IS_TRASHED) == 1

    @Test
    fun trashSendsTheItemUrisAndCreditsTheTrashedRows() = runTest {
        val items = library(3)
        val result = engine.trash(items)
        assertEquals(listOf(Request("trash", true, items.map { it.key })), system.requests)
        assertEquals(items.map { it.key }.toSet(), result.affected)
        assertFalse(result.declined)
        assertTrue(items.all(::trashed))
    }

    /** SAFE-07: 5 requested, 1 vanished before the request, 1 still there after RESULT_OK: 3 credited. */
    @Test
    fun safe07_creditsOnlyConfirmedRemovals() = runTest {
        val items = library(5)
        store.vanish(listOf(items[0].key))
        system.apply = { r -> store.set(r.keys - items[1].key, MediaColumns.IS_TRASHED, 1) }
        val result = engine.trash(items)
        assertEquals(items.drop(1).map { it.key }, system.requests.single().keys)
        assertEquals(items.drop(2).map { it.key }.toSet(), result.affected)
        assertEquals(setOf(items[0].key, items[1].key), result.failed)
    }

    /** SAFE-07, SAFE-17: under partial access a row that is gone after the consent is not credited; under full access it is. */
    @Test
    fun safe07_partialAccessAbsenceNotCredited() = runTest {
        val items = library(4)
        system.apply = { r -> store.vanish(r.keys) }
        access.current.value = AccessState(MediaAccess.Partial, canManageMedia = false, canNotify = false)
        assertEquals(emptySet<String>(), engine.trash(items.take(2)).affected)
        access.current.value = AccessState(MediaAccess.Full, canManageMedia = false, canNotify = false)
        assertEquals(items.drop(2).map { it.key }.toSet(), engine.trash(items.drop(2)).affected)
    }

    /** SAFE-08: a decline on the first chunk changes nothing and credits nothing. */
    @Test
    fun safe08_declineKeepsEverything() = runTest {
        val items = library(3)
        system.answer = { false }
        val result = engine.trash(items)
        assertTrue(result.declined)
        assertEquals(emptySet<String>(), result.affected)
        assertEquals(1, system.requests.size)
        assertFalse(items.any(::trashed))
    }

    /** SAFE-09: 4,500 items go out as 2,000 + 2,000 + 500; a decline on chunk 2 credits chunk 1 only and sends no chunk 3. */
    @Test
    fun safe09_declineOnChunk2CreditsChunk1Only() = runTest {
        val items = library(4500)
        assertEquals(listOf(2000, 2000, 500), engine.trash(items).let { system.requests.map { it.keys.size } })
        items.forEach { store.set(listOf(it.key), MediaColumns.IS_TRASHED, 0) }
        system.requests.clear()

        system.answer = { it != 1 }
        val result = engine.trash(items)
        assertEquals(listOf(2000, 2000), system.requests.map { it.keys.size })
        assertTrue(result.declined)
        assertEquals(items.take(2000).map { it.key }.toSet(), result.affected)
        assertEquals(2500, result.failed.size)
        assertEquals(2000, items.count(::trashed))
    }

    /** SAFE-09: an exception in a chunk credits nothing from that chunk and stops the batch; earlier chunks keep their credit. */
    @Test
    fun safe09_exceptionCreditsNothingForChunk() = runTest {
        val items = library(4500)
        system.failOn = 1
        val result = engine.trash(items)
        assertEquals(1, system.requests.size)
        assertFalse(result.declined)
        assertEquals(items.take(2000).map { it.key }.toSet(), result.affected)
        assertNotNull(result.error)
    }

    /** SAFE-07: a re-query that fails after RESULT_OK confirms nothing, even under full access. */
    @Test
    fun safe07_failedRequeryCreditsNothing() = runTest {
        val items = library(4)
        system.apply = { r ->
            store.set(r.keys, MediaColumns.IS_TRASHED, 1)
            store.nullCursor = true
        }
        val noCursor = engine.trash(items.take(2))
        assertEquals(emptySet<String>(), noCursor.affected)
        assertFalse(noCursor.declined)

        store.nullCursor = false
        system.apply = { r ->
            store.set(r.keys, MediaColumns.IS_TRASHED, 1)
            volumes = emptySet()
        }
        assertEquals(emptySet<String>(), engine.trash(items.drop(2)).affected)
    }

    @Test
    fun trashRestoreAndFavoriteSkipAnIdReusedDuringAnEarlierConsent() = runTest {
        for (kind in listOf("trash", "restore", "favorite")) {
            val items = library(2001, trashed = kind == "restore")
            system.answer = {
                store.set(listOf(items.last().key), MediaColumns.SIZE, 45)
                true
            }
            val result = when (kind) {
                "trash" -> engine.trash(items)
                "restore" -> engine.restore(items)
                else -> engine.setFavorite(items, favorite = true)
            }
            assertEquals("$kind should prompt only for the first chunk", listOf(2000), system.requests.map { it.keys.size })
            assertEquals(2000, result.affected.size)
            assertEquals(setOf(items.last().key), result.failed)
            store.vanish(items.map { it.key })
            system.requests.clear()
        }
    }

    @Test
    fun sameKeyWithDifferentFingerprintAfterConsentIsNotCredited() = runTest {
        val item = library(1).single()
        system.apply = { request ->
            store.set(request.keys, MediaColumns.SIZE, 45)
            store.set(request.keys, MediaColumns.IS_TRASHED, 1)
        }
        assertTrue(engine.trash(listOf(item)).affected.isEmpty())
    }

    @Test
    fun chunksAt2000Boundary() = runTest {
        val items = library(2001)
        engine.trash(items.take(2000))
        assertEquals(listOf(2000), system.requests.map { it.keys.size })
        items.take(2000).forEach { store.set(listOf(it.key), MediaColumns.IS_TRASHED, 0) }
        system.requests.clear()
        assertEquals(2001, engine.trash(items).affected.size)
        assertEquals(listOf(2000, 1), system.requests.map { it.keys.size })
    }

    @Test
    fun nothingPresentSendsNoRequest() = runTest {
        val result = engine.trash(listOf(mediaItem(1), mediaItem(2)))
        assertEquals(emptyList<Request>(), system.requests)
        assertEquals(emptySet<String>(), result.affected)
        assertFalse(result.declined)
    }

    /** SAFE-20: restore sends and re-queries exactly the trashed keys of the given batch; other trashed items stay trashed. */
    @Test
    fun safe20_restoreRequeriesExactlyTheGivenBatch() = runTest {
        val items = library(5, trashed = true)
        val notTrashed = mediaItem(6).also { store.add(it) }
        val batch = items.take(2) + notTrashed
        store.queries.clear()
        val result = engine.restore(batch)
        assertEquals(listOf(Request("trash", false, items.take(2).map { it.key })), system.requests)
        assertEquals(items.take(2).map { it.key }.toSet(), result.affected)
        assertEquals(listOf(listOf("1", "2", "6"), listOf("1", "2")), store.queries.map { it.args.drop(2) })
        assertTrue(items.drop(2).all(::trashed))
    }

    @Test
    fun restoreCreditsOnlyRowsNowPresent() = runTest {
        val items = library(3, trashed = true)
        system.apply = { r -> store.set(r.keys.take(2), MediaColumns.IS_TRASHED, 0) }
        assertEquals(items.take(2).map { it.key }.toSet(), engine.restore(items).affected)
    }

    @Test
    fun snackbarUsesConfirmedTrashGenerationButCannotRestoreAnEditedOrUnverifiedRow() = runTest {
        val items = library(4)
        val (unchanged, edited, absent, unrelated) = items
        store.set(listOf(unrelated.key), MediaColumns.IS_TRASHED, 1)
        system.apply = { request ->
            if (request.value) {
                val confirmed = request.keys - absent.key
                store.set(confirmed, MediaColumns.IS_TRASHED, 1)
                items.filter { it.key in confirmed }.forEach { item ->
                    store.set(listOf(item.key), MediaColumns.GENERATION_MODIFIED, item.generationModified.toInt() + 1)
                }
                store.vanish(listOf(absent.key))
            } else {
                store.set(request.keys, MediaColumns.IS_TRASHED, 0)
            }
        }
        val ledger = FakeCleanupLedger()
        val flow = CleanupDeleteFlow(FakeMediaRepository(items), access, engine, ledger)
        val outcome = flow.delete(CleanupKind.Screenshots, items.take(3))
        val notice = checkNotNull(outcome.notice)
        assertEquals(items.take(3), outcome.credited)
        assertEquals(items.take(2).map { it.copy(generationModified = it.generationModified + 1) }, notice.restoreItems)
        store.set(listOf(edited.key), MediaColumns.GENERATION_MODIFIED, edited.generationModified.toInt() + 2)
        // A row absent at confirmation can reappear; it must still not be sent from this notice.
        store.insert(store.values(absent.copy(generationModified = absent.generationModified + 1), trashed = true))
        assertEquals(setOf(unchanged.key), flow.restore(notice).affected)
        assertEquals(listOf(unchanged.key), system.requests.last().keys)
        assertTrue(listOf(edited, absent, unrelated).all(::trashed))
        assertEquals(listOf(3, -1), ledger.events.value.map { it.itemCount })
    }

    /** SAFE-04: a trashed row stays in MediaStore and comes back on restore; nothing is deleted. */
    @Test
    fun safe04_trashKeepsTheRowRestorable() = runTest {
        val items = library(2)
        val trash = engine.trash(items)
        assertTrue(items.all(::trashed))
        assertEquals(items.map { it.key }.toSet(), engine.restore(trash.restoreItems).affected)
        assertFalse(items.any(::trashed))
        assertTrue(system.requests.all { it.kind == "trash" })
    }

    /** SP2: favorite has no dialog today, but a RESULT_CANCELED is still a decline. */
    @Test
    fun favoriteGoesThroughConsentAndHandlesCancel() = runTest {
        val items = library(2)
        system.answer = { false }
        val declined = engine.setFavorite(items, favorite = true)
        assertTrue(declined.declined)
        assertFalse(items.any { store.flag(it.key, MediaColumns.IS_FAVORITE) == 1 })

        system.answer = { true }
        system.apply = { r -> store.set(r.keys.take(1), MediaColumns.IS_FAVORITE, 1) }
        assertEquals(setOf(items[0].key), engine.setFavorite(items, favorite = true).affected)
        assertEquals(listOf("favorite", "favorite"), system.requests.map { it.kind })
    }

    @Test
    fun writeGrantCoversThePresentItems() = runTest {
        val items = library(2)
        val gone = mediaItem(9)
        val result = engine.requestWrite(items + gone)
        assertEquals(listOf(Request("write", true, items.map { it.key })), system.requests)
        assertEquals(items.map { it.key }.toSet(), result.affected)
        assertEquals(setOf(gone.key), result.failed)
    }
}
