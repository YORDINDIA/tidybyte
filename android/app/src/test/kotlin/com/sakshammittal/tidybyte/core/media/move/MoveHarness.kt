package com.sakshammittal.tidybyte.core.media.move

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.IntentSender
import android.net.Uri
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.sakshammittal.tidybyte.core.data.db.AssetFingerprint
import com.sakshammittal.tidybyte.core.data.db.MoveState
import com.sakshammittal.tidybyte.core.data.db.PendingMove
import com.sakshammittal.tidybyte.core.data.db.TidyDatabase
import com.sakshammittal.tidybyte.core.data.guard.FingerprintAssetKeyGuard
import com.sakshammittal.tidybyte.core.media.api.DeckDecision
import com.sakshammittal.tidybyte.core.media.api.MediaItem
import com.sakshammittal.tidybyte.core.media.mutation.MediaRequestFactory
import com.sakshammittal.tidybyte.core.media.mutation.MediaStoreMutations
import com.sakshammittal.tidybyte.core.media.mutation.MoveQueue
import com.sakshammittal.tidybyte.fakes.FakeAccessRepository
import com.sakshammittal.tidybyte.fakes.FakeMediaRepository
import com.sakshammittal.tidybyte.fakes.mediaItem

/**
 * A move engine on an in-memory Room database and [FakeMediaRepository]. Stands in for `createWriteRequest`, the
 * consent dialog ([answer], by request index) and the `RELATIVE_PATH` update ([relocateFails] names keys whose update
 * throws). Throws above 2,000 URIs per request, like API 36.
 */
class MoveHarness {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    val db: TidyDatabase = Room.inMemoryDatabaseBuilder(context, TidyDatabase::class.java).allowMainThreadQueries().build()
    val media = FakeMediaRepository()
    val access = FakeAccessRepository()
    var volumes = setOf("external_primary")
    val requests = mutableListOf<List<String>>()
    var answer: (index: Int) -> Boolean = { true }
    var relocateFails: Set<String> = emptySet()

    private val system = object : MediaRequestFactory {
        override fun trash(uris: List<Uri>, trashed: Boolean): IntentSender = error("A move never trashes")
        override fun favorite(uris: List<Uri>, favorite: Boolean): IntentSender = error("A move never favorites")
        override fun write(uris: List<Uri>): IntentSender {
            require(uris.size <= 2000) { "URI list restricted to 2000 per request" }
            requests += uris.map { "${it.pathSegments[0]}:${it.lastPathSegment}" }
            return PendingIntent.getActivity(context, requests.size, Intent(), PendingIntent.FLAG_IMMUTABLE).intentSender
        }
    }

    private val queue = MoveQueue(db.moves(), FingerprintAssetKeyGuard(db.fingerprints(), media, access), media) { item, path ->
        check(item.key !in relocateFails) { "update of ${item.key} failed" }
        media.library = media.library.map { if (it.key == item.key) it.copy(relativePath = path) else it }
    }

    val engine = MediaStoreMutations(context, access, { answer(requests.lastIndex) }, { volumes }, system, queue)
    val state = MovesState(db.moves(), db.deck(), engine)

    /** Puts [items] in the library and files each into [to] the way a swipe does: fingerprint, deck entry, queued move. */
    suspend fun file(items: List<MediaItem>, to: String = "Pictures/Trips/", session: String = "s1", deckKey: String? = "allMedia") {
        media.library += items
        items.forEach {
            db.deck().record(deckKey, AssetFingerprint.of(it), DeckDecision.Album, to, it.relativePath, session, 1)
        }
    }

    fun library(count: Int, from: Long = 1) = (from until from + count).map { mediaItem(it) }

    fun pathOf(item: MediaItem) = media.library.single { it.key == item.key }.relativePath

    suspend fun row(item: MediaItem): PendingMove? = db.moves().get(item.key)

    suspend fun stateOf(item: MediaItem): MoveState? = row(item)?.state

    fun close() = db.close()
}
