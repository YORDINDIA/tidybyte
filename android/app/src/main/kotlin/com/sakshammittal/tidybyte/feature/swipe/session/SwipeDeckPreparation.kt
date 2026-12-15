package com.sakshammittal.tidybyte.feature.swipe.session

import com.sakshammittal.tidybyte.core.media.api.AccessRepository
import com.sakshammittal.tidybyte.core.media.api.MediaAccess
import com.sakshammittal.tidybyte.core.media.api.MediaQueries
import com.sakshammittal.tidybyte.core.media.api.MediaRepository
import com.sakshammittal.tidybyte.core.media.api.SwipeFilter
import com.sakshammittal.tidybyte.feature.swipe.deck.DeckCard
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** One speculative display read from Swipe Home. Decisions and file operations always use live data. */
class SwipeDeckPreparation internal constructor(
    private val media: MediaRepository,
    private val access: AccessRepository,
    private val volumes: () -> Map<String, Pair<String, Long>>,
) {
    private data class Stamp(val epoch: Int, val volumes: Map<String, Pair<String, Long>>)
    private data class Prepared(val stamp: Stamp, val cards: List<DeckCard>, val bursts: Map<String, List<String>>)

    // The UI scope owns this handle. Stop, revocation and leaving Swipe discard the whole result.
    private var pending: Deferred<Prepared?>? = null

    private suspend fun stamp(): Stamp? = withContext(Dispatchers.IO) {
        access.refresh()
        if (access.state.value.media != MediaAccess.Full) return@withContext null
        val current = volumes()
        if (current.isEmpty()) null else Stamp(media.epoch.value, current)
    }

    internal fun start(scope: CoroutineScope) {
        clear()
        if (access.state.value.media != MediaAccess.Full) return
        pending = scope.async(Dispatchers.Default) {
            try {
                val before = stamp() ?: return@async null
                val items = media.queryForReconciliation(MediaQueries.all, emptyList()) ?: return@async null
                currentCoroutineContext().ensureActive()
                val (cards, bursts) = groupCards(items)
                Prepared(before, cards, bursts)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // The regular read shows Retry if the provider remains unavailable.
                null
            }
        }
    }

    internal fun clear() {
        pending?.cancel()
        pending = null
    }

    internal suspend fun take(filter: SwipeFilter, swiped: Set<String>): Pair<List<DeckCard>, List<DeckCard>>? {
        if (filter != SwipeFilter.NotSwipedYet && filter != SwipeFilter.AllMedia) return null
        val job = pending ?: return null
        try {
            val prepared = job.await() ?: return null
            val visible = withContext(Dispatchers.Default) {
                unswipedCards(prepared.cards, prepared.bursts, swiped)
            }
            if (stamp() != prepared.stamp || pending !== job) return null
            return prepared.cards to visible
        } catch (_: CancellationException) {
            currentCoroutineContext().ensureActive()
            return null
        } catch (_: Exception) {
            return null
        } finally {
            if (pending === job) clear()
        }
    }
}
