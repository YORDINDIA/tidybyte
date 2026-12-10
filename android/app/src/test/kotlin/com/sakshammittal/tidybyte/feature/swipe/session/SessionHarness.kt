package com.sakshammittal.tidybyte.feature.swipe.session

import android.content.Context
import android.os.Looper
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.lifecycle.SavedStateHandle
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.sakshammittal.tidybyte.core.data.db.SwipeRecord
import com.sakshammittal.tidybyte.core.data.db.TidyDatabase
import com.sakshammittal.tidybyte.core.media.api.MediaItem
import com.sakshammittal.tidybyte.core.media.api.MediaRepository
import com.sakshammittal.tidybyte.core.media.api.SwipeDecision
import com.sakshammittal.tidybyte.core.media.api.SwipeFilter
import com.sakshammittal.tidybyte.core.media.api.deckKey
import com.sakshammittal.tidybyte.core.media.delete.CleanupDeleteFlow
import com.sakshammittal.tidybyte.fakes.FakeAccessRepository
import com.sakshammittal.tidybyte.fakes.FakeCleanupLedger
import com.sakshammittal.tidybyte.fakes.FakeMediaMutations
import com.sakshammittal.tidybyte.fakes.FakeMediaRepository
import com.sakshammittal.tidybyte.fakes.testPreferences
import com.sakshammittal.tidybyte.feature.swipe.deck.DeckAction
import com.sakshammittal.tidybyte.feature.swipe.decks.WorstShotsScanner
import kotlinx.coroutines.CoroutineScope
import org.robolectric.Shadows.shadowOf
import java.io.File

/**
 * A swipe session on an in-memory database and the fakes. Room runs on its own threads: await the `Job` an action
 * returns, or [SwipeSessionViewModel.idle]. ViewModel tests set Main to a `StandardTestDispatcher` and pass
 * `backgroundScope` as [appScope].
 */
class SessionHarness(private val appScope: CoroutineScope, library: List<MediaItem>, dir: File) {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    val db: TidyDatabase = Room.inMemoryDatabaseBuilder(context, TidyDatabase::class.java).allowMainThreadQueries().build()
    val deck get() = db.deck()
    val moves get() = db.moves()
    val media = FakeMediaRepository(library)
    val access = FakeAccessRepository()
    val mutations = FakeMediaMutations()
    val ledger = FakeCleanupLedger()
    val flow = CleanupDeleteFlow(media, access, mutations, ledger)
    val preferences = testPreferences(dir, appScope)
    var now = 1_000L

    fun session(
        filter: SwipeFilter = SwipeFilter.AllMedia,
        deckKey: String? = filter.deckKey,
        handle: SavedStateHandle = SavedStateHandle(),
        customKeys: (String) -> List<String>? = { null },
        reviewReason: suspend (MediaItem) -> String? = { null },
        worstShots: WorstShotsScanner? = null,
        media: MediaRepository = this.media,
    ) = SwipeSessionViewModel(
        handle, filter, deckKey, media, deck, moves, mutations, flow, access, preferences, appScope,
        clock = { now }, customKeys = customKeys, reviewReason = reviewReason, worstShots = worstShots,
    )

    /** A loaded session. */
    suspend fun started(filter: SwipeFilter = SwipeFilter.AllMedia, deckKey: String? = filter.deckKey, handle: SavedStateHandle = SavedStateHandle()) =
        session(filter, deckKey, handle).also { it.idle() }

    /** The key's `swipe_record` row; DeckDao reads only the keys. */
    fun record(key: String): SwipeRecord? =
        db.openHelper.readableDatabase.query("SELECT decision, albumPath, swipedAt FROM swipe_record WHERE assetKey = ?", arrayOf(key)).use {
            if (!it.moveToFirst()) null else SwipeRecord(key, SwipeDecision.valueOf(it.getString(0)), it.getString(1), it.getLong(2))
        }

    fun close() = db.close()
}

/** The top card's item. */
val SwipeSessionViewModel.top: MediaItem get() = upcoming!!.first().item

/** Decides the top card and waits for its writes. */
suspend fun SwipeSessionViewModel.swipe(action: DeckAction) {
    decide(top, action)?.join()
}

/** The same saved state after a process death: a new handle with the old values. */
fun SavedStateHandle.restored() = SavedStateHandle(keys().associateWith { get<Any>(it) })

/**
 * Waits for [condition] while it runs the main looper: Room answers from its own threads through `Dispatchers.Main`,
 * which `waitUntil` does not drain under Robolectric.
 */
fun ComposeTestRule.awaitMain(condition: () -> Boolean) {
    val end = System.currentTimeMillis() + 5_000
    while (!condition()) {
        check(System.currentTimeMillis() < end) { "Condition still false after 5 s" }
        shadowOf(Looper.getMainLooper()).idle()
        waitForIdle()
        Thread.sleep(5)
    }
    waitForIdle()
}
