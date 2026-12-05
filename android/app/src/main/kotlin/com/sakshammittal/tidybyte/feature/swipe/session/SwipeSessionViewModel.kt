package com.sakshammittal.tidybyte.feature.swipe.session

import androidx.annotation.VisibleForTesting
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.sakshammittal.tidybyte.core.data.api.CleanupKind
import com.sakshammittal.tidybyte.core.data.api.DeletionNotice
import com.sakshammittal.tidybyte.core.data.db.AssetFingerprint
import com.sakshammittal.tidybyte.core.data.db.DeckDao
import com.sakshammittal.tidybyte.core.data.db.MoveDao
import com.sakshammittal.tidybyte.core.data.db.MoveState
import com.sakshammittal.tidybyte.core.data.db.SwipeRecord
import com.sakshammittal.tidybyte.core.data.prefs.AppSettings
import com.sakshammittal.tidybyte.core.data.prefs.PrefKeys
import com.sakshammittal.tidybyte.core.data.prefs.Preferences
import com.sakshammittal.tidybyte.core.media.api.AccessRepository
import com.sakshammittal.tidybyte.core.media.api.DeckDecision
import com.sakshammittal.tidybyte.core.media.api.MediaAccess
import com.sakshammittal.tidybyte.core.media.api.MediaItem
import com.sakshammittal.tidybyte.core.media.api.MediaMutations
import com.sakshammittal.tidybyte.core.media.api.MediaQueries
import com.sakshammittal.tidybyte.core.media.api.MediaRepository
import com.sakshammittal.tidybyte.core.media.api.SwipeDecision
import com.sakshammittal.tidybyte.core.media.api.SwipeFilter
import com.sakshammittal.tidybyte.core.media.api.toQuery
import com.sakshammittal.tidybyte.core.media.burst.Burst
import com.sakshammittal.tidybyte.core.media.burst.BurstGrouping
import com.sakshammittal.tidybyte.core.media.delete.CleanupDeleteFlow
import com.sakshammittal.tidybyte.core.media.delete.DeleteOutcome
import com.sakshammittal.tidybyte.feature.swipe.deck.DeckAction
import com.sakshammittal.tidybyte.feature.swipe.deck.DeckCard
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.UUID

/** One undo step: the card and the decision it got. */
data class UndoStep(val key: String, val kind: DeckDecision)

/** A message for the session's snackbar. Plain classes, so the same text twice shows twice. */
sealed interface SessionNotice {
    /** The mark toast with Undo. [long]: the first marks explain that nothing is deleted yet. */
    class Marked(val key: String, val long: Boolean) : SessionNotice
    data object CantUndo : SessionNotice
    data object OutOfOrder : SessionNotice
    data object MoveBackCancelled : SessionNotice
    class UndoFailed(val reason: String) : SessionNotice

    /** A commit: [changed] marks were dropped unsent, [movesChanged] filed items were not moved. */
    class Deleted(val outcome: DeleteOutcome, val changed: Int, val movesChanged: Int) : SessionNotice
}

/**
 * The swipe session (AND-16, AND-19, iOS `SwipeSessionViewModel.swift`). A mark deletes nothing: [commit] is the one
 * confirm (SAFE-03). Marks, the undo history, the position and the session id live in [handle] and Room, so they
 * survive rotation and process death (SAFE-13).
 *
 * Every store write and request runs in [appScope] on Main, one after another: leaving the screen cancels none of
 * them, a later undo never overtakes the decision it reverts, and the state below has one thread. [customKeys]
 * resolves a `SwipeFilter.Custom` handoff key; [reviewReason] captions the top card (PRD §2.10).
 */
class SwipeSessionViewModel(
    private val handle: SavedStateHandle,
    val filter: SwipeFilter,
    val deckKey: String?,
    private val media: MediaRepository,
    private val deck: DeckDao,
    private val moves: MoveDao,
    private val mutations: MediaMutations,
    private val cleanupDelete: CleanupDeleteFlow,
    private val access: AccessRepository,
    private val preferences: Preferences,
    private val appScope: CoroutineScope,
    private val clock: () -> Long = System::currentTimeMillis,
    private val customKeys: (String) -> List<String>? = { null },
    private val reviewReason: suspend (MediaItem) -> String? = { null },
) : ViewModel() {
    val sessionId: String = handle[SESSION] ?: UUID.randomUUID().toString().also { handle[SESSION] = it }

    val settings: StateFlow<AppSettings?> = preferences.settings.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    /** Start Over waits while this deck has queued moves (PRD §2.8). */
    val startOverBlocked: StateFlow<Boolean> =
        deckKey?.let { key -> moves.observeQueuedCountInDeck(key).map { it > 0 }.stateIn(viewModelScope, SharingStarted.Eagerly, false) }
            ?: MutableStateFlow(false)

    /** The undecided cards, top first; null while the deck loads. */
    var upcoming by mutableStateOf<List<DeckCard>?>(null)
        private set

    /** Cards decided in this session: the N of "N of M". */
    var passed by mutableIntStateOf(handle[PASSED] ?: 0)
        private set

    /** Marked keys, oldest first. */
    var pending by mutableStateOf<List<String>>(handle.get<ArrayList<String>>(MARKS).orEmpty())
        private set

    var history by mutableStateOf(savedHistory())
        private set

    /** The card waiting on top for the album picker (PRD §2.6). */
    var albumFor by mutableStateOf<MediaItem?>(null)
        private set

    var committing by mutableStateOf(false)
        private set

    /** A reverse move waits for its consent dialog. */
    var reversing by mutableStateOf(false)
        private set

    private var undoing by mutableStateOf(false)

    /** Cards the filter yields, decided ones included. */
    var baseCount by mutableIntStateOf(0)
        private set

    var reason by mutableStateOf<String?>(null)
        private set

    var notice by mutableStateOf<SessionNotice?>(null)
        private set

    /** The last commit's error text, for the "Deletion Error" banner with Try Again. */
    var deletionError by mutableStateOf<String?>(null)
        private set

    var exitDialog by mutableStateOf(false)
        private set

    var exited by mutableStateOf(false)
        private set

    val canUndo: Boolean get() = history.isNotEmpty() && !committing && !reversing && !undoing && albumFor == null

    /** A saved deck with nothing left that Start Over can refill (`SwipeSessionViewModel.swift:118-121`). */
    val canStartOver: Boolean
        get() = deckKey != null && filter != SwipeFilter.NotSwipedYet && filter != SwipeFilter.LargestFirst &&
            baseCount > 0 && upcoming?.isEmpty() == true

    private val writes = Mutex()
    private var base: Map<String, DeckCard> = emptyMap()
    private var customCache: List<String>? = null
    private var marksRestored = false
    private var undoHints: Int? = null
    private var reasonKey: String? = null
    private var reasonJob: Job? = null

    /** Builds the deck again: the first load, Try Again. */
    fun load(): Job {
        upcoming = null
        return serial(viewModelScope) { loadNow() }
    }

    fun decide(item: MediaItem, action: DeckAction): Job? = when (action) {
        // The deck parks the card; the picker decides (PRD §2.6).
        DeckAction.Album -> null.also { albumFor = item }
        DeckAction.Delete -> mark(item)
        DeckAction.Keep -> settle(item, DeckDecision.Keep, SwipeDecision.Kept, null)
        DeckAction.Skip -> settle(item, DeckDecision.Skip, SwipeDecision.Skipped, null)
    }

    // shortcut: folder list only, AND-17 adds recents, New Album and Keep Without Album in Wave 4
    fun pickAlbum(relativePath: String): Job? {
        val item = albumFor ?: return null
        albumFor = null
        return settle(item, DeckDecision.Album, SwipeDecision.AddedToAlbum, relativePath)
    }

    /** The picker closed with no folder: the card stays on top (`SwipeSessionViewModel.swift:635-638`). */
    fun dismissAlbum() {
        albumFor = null
    }

    /**
     * Undo of the newest step (PRD §2.7). Blocked while the album picker is open (SWIPE-06), during a commit and during
     * another undo.
     */
    fun undo(): Job? {
        val step = history.lastOrNull()
        if (step == null || !canUndo) return null
        val key = step.key
        return when (step.kind) {
            DeckDecision.Marked -> {
                history = saveHistory(history.dropLast(1))
                if (key !in pending) {
                    // A commit trashed it: drop the step and rewind nothing (SAFE-16).
                    notify(SessionNotice.CantUndo)
                    null
                } else {
                    savePending(pending - key)
                    rewind(key)
                    serial(appScope) { deckKey?.let { deck.remove(listOf(key), it) } }
                }
            }
            DeckDecision.Album -> undoAlbum(key)
            else -> {
                history = saveHistory(history.dropLast(1))
                rewind(key)
                serial(appScope) {
                    deck.deleteRecords(listOf(key))
                    deckKey?.let { deck.remove(listOf(key), it) }
                }
            }
        }
    }

    /** The mark toast's Undo (`SwipeSessionView.swift:75-96`): only while that mark is pending and is the newest step. */
    fun undoMark(key: String): Job? {
        if (key !in pending || UndoStep(key, DeckDecision.Marked) !in history) {
            notify(SessionNotice.CantUndo)
            return null
        }
        if (history.last() != UndoStep(key, DeckDecision.Marked)) {
            notify(SessionNotice.OutOfOrder)
            return null
        }
        return undo()
    }

    /**
     * "Delete N items" (PRD §2.5 step 4): what is still marked goes to the trash, then the session's moves apply (trash
     * first, §2.6). Failed keys stay marked (SAFE-08, SAFE-09).
     */
    fun commit(): Job? {
        if (committing || pending.isEmpty()) return null
        exitDialog = false
        deletionError = null
        committing = true
        return serial(appScope) {
            try {
                commitNow()
            } finally {
                committing = false
            }
        }
    }

    /** The snackbar's Restore: that batch only (SAFE-20). */
    fun restore(notice: DeletionNotice): Job = appScope.launch { cleanupDelete.restore(notice) }

    fun dismissDeletion(notice: DeletionNotice) = cleanupDelete.dismiss(notice)

    fun dismissError() {
        deletionError = null
    }

    /** The screen showed [shown]. A newer notice stays. */
    fun consume(shown: SessionNotice) {
        if (notice === shown) notice = null
    }

    /**
     * Back and Exit (SWIPE-02): marks wait for a decision in the exit dialog. A saved deck's marks already sit in Room,
     * and "Keep for Later" always leaves, so the iOS `marksSavedForLater` flag never matters here.
     */
    fun requestExit() {
        if (committing) return
        if (pending.isEmpty()) leave() else exitDialog = true
    }

    /** The trash-count button. shortcut: opens the exit dialog, AND-18 adds the review screen in Wave 4. */
    fun openReview() {
        if (pending.isNotEmpty() && !committing) exitDialog = true
    }

    fun cancelExit() {
        exitDialog = false
    }

    /** The marks stay in the saved deck; its home card shows "N marked" (PRD §2.5 step 7). */
    fun keepForLater() {
        if (deckKey != null) leave()
    }

    /** "Keep All Items" (PRD §2.5 step 6): only the marks this session shows; hidden ones stay (SAFE-17). */
    fun keepAll() {
        val keys = pending
        savePending(emptyList())
        serial(appScope) { deckKey?.let { deck.remove(keys, it) } }
        leave()
    }

    /** "Start Over" (PRD §2.8): keep, skip and album decisions go, the marks stay. */
    fun startOver(): Job? {
        val key = deckKey
        if (key == null || !canStartOver || startOverBlocked.value) return null
        upcoming = null
        return serial(viewModelScope) {
            deck.removeKinds(listOf(DeckDecision.Keep, DeckDecision.Skip, DeckDecision.Album), key)
            history = saveHistory(emptyList())
            savePassed(0)
            loadNow()
        }
    }

    fun zoomHintShown() {
        appScope.launch { preferences.set(PrefKeys.hasSeenZoomHint, true) }
    }

    private suspend fun loadNow() {
        val cards = cards()
        base = cards.associateBy { it.item.key }
        baseCount = cards.size
        val decided = deckKey?.let { deck.decisions(it) }.orEmpty()
        if (deckKey != null && !marksRestored) {
            marksRestored = true
            restoreSavedMarks(decided.filter { it.decision == DeckDecision.Marked }.map { it.assetKey })
        }
        val hidden = decided.mapTo(HashSet()) { it.assetKey } + pending
        show(cards.filterNot { it.item.key in hidden })
    }

    private suspend fun cards(): List<DeckCard> {
        val items = when (filter) {
            is SwipeFilter.Custom -> {
                // The handoff gives its list once; Try Again and Start Over reuse it.
                val keys = customCache ?: customKeys(filter.handoffKey).orEmpty().also { customCache = it }
                val found = media.items(keys)
                keys.mapNotNull(found::get)
            }
            // AND-20 (Wave 5) scores Worst Shots; until then the screen shows a placeholder.
            SwipeFilter.WorstShots -> return emptyList()
            else -> media.query(checkNotNull(filter.toQuery()))
        }
        val unswiped = filter == SwipeFilter.NotSwipedYet || filter == SwipeFilter.LargestFirst
        val swiped = if (unswiped) deck.swipedKeys().toHashSet() else emptySet()
        return withContext(Dispatchers.Default) { deckCards(items, swiped) }
    }

    /** A saved deck's marks come back once per session (`SwipeSessionViewModel.swift:380-404`). */
    private suspend fun restoreSavedMarks(marked: List<String>) {
        if (marked.isEmpty()) return
        val found = media.items(marked)
        // Partial access hides files that still exist: only full access proves a file is gone (SAFE-17).
        if (access.state.value.media == MediaAccess.Full) deck.removeEverywhere(marked.filterNot { it in found })
        savePending(pending + marked.filter { it in found && it !in pending })
    }

    private fun mark(item: MediaItem): Job {
        advance(item, DeckDecision.Marked)
        savePending(pending - item.key + item.key)
        val hints = undoHints ?: settings.value?.swipeUndoHintCount ?: 0
        undoHints = hints + 1
        notify(SessionNotice.Marked(item.key, long = hints < LONG_HINTS))
        appScope.launch { preferences.set(PrefKeys.swipeUndoHintCount, hints + 1) }
        // No swipe_record: a discarded mark must show again in Not Swiped Yet (PRD §2.5 step 1).
        return serial(appScope) {
            deck.record(deckKey, AssetFingerprint.of(item), DeckDecision.Marked, null, item.relativePath, sessionId, clock())
        }
    }

    private fun settle(item: MediaItem, decision: DeckDecision, record: SwipeDecision, albumPath: String?): Job {
        advance(item, decision)
        savePending(pending - item.key)
        return serial(appScope) {
            val now = clock()
            deck.record(deckKey, AssetFingerprint.of(item), decision, albumPath, item.relativePath, sessionId, now)
            deck.upsertRecord(SwipeRecord(item.key, record, albumPath, now))
        }
    }

    private fun undoAlbum(key: String): Job {
        undoing = true
        return serial(appScope) {
            try {
                if (moves.get(key)?.state == MoveState.Applied) {
                    // The write grant ended with the commit: moving back needs a new consent (PRD §2.7).
                    reversing = true
                    val result = try {
                        mutations.reverseMoves(listOf(key))
                    } finally {
                        reversing = false
                    }
                    if (key !in result.affected) {
                        val why = if (result.declined) SessionNotice.MoveBackCancelled else SessionNotice.UndoFailed(result.error?.localizedMessage.orEmpty())
                        notify(why)
                        return@serial
                    }
                }
                // Record and deck entry before the move row: a crash in between never leaves a filed item with no move.
                deck.deleteRecords(listOf(key))
                deckKey?.let { deck.remove(listOf(key), it) }
                moves.deleteQueued(key)
                moves.deleteFailed(key)
                val at = history.lastIndexOf(UndoStep(key, DeckDecision.Album))
                if (at >= 0) history = saveHistory(history.toMutableList().apply { removeAt(at) })
                rewind(key)
            } finally {
                undoing = false
            }
        }
    }

    private suspend fun commitNow() {
        // A keep in another deck clears a mark here: delete only what is still marked.
        deckKey?.let { key ->
            val still = deck.markedKeys(key).toHashSet()
            savePending(pending.filter { it in still })
        }
        val keys = pending
        if (keys.isNotEmpty()) {
            val now = media.items(keys)
            val prints = deck.fingerprints(keys).associateBy { it.assetKey }
            // The reference is the file as it was marked, so a changed file never reaches the trash (PRD §1.1).
            val marked = keys.mapNotNull { key ->
                val fp = prints[key] ?: return@mapNotNull null
                now[key]?.copy(sizeBytes = fp.sizeBytes, dateTakenMs = fp.dateTakenMs, displayName = fp.displayName, mimeType = fp.mimeType)
            }
            val unchecked = keys.filter { it in now && it !in prints }
            val gone = if (access.state.value.media == MediaAccess.Full) keys.filter { it !in now } else emptyList()
            val outcome = cleanupDelete.delete(CleanupKind.Swipe, marked)
            val done = outcome.credited.map { it.key } + outcome.dropped + gone + unchecked
            deck.removeEverywhere(done)
            savePending(pending - done.toSet())
            deletionError = outcome.error?.let { it.localizedMessage ?: it.javaClass.simpleName }
            val moved = mutations.applyPendingMoves(sessionId)
            notify(SessionNotice.Deleted(outcome, outcome.dropped.size + gone.size + unchecked.size, moved.dropped.size))
        } else {
            mutations.applyPendingMoves(sessionId)
        }
    }

    private fun leave() {
        exitDialog = false
        // Any exit applies this session's moves (PRD §2.6). shortcut: predictive back, the tab-change gate and
        // deep-link parking are AND-18 in Wave 4.
        serial(appScope) { mutations.applyPendingMoves(sessionId) }
        exited = true
    }

    private fun advance(item: MediaItem, kind: DeckDecision) {
        show(upcoming.orEmpty().filterNot { it.item.key == item.key })
        savePassed(passed + 1)
        history = saveHistory(history + UndoStep(item.key, kind))
    }

    /** The undone card goes back on top; the deck flies it home with `SwipeMotion.undoReturn`. */
    private fun rewind(key: String) {
        savePassed(maxOf(0, passed - 1))
        val card = base[key] ?: return
        show(listOf(card) + upcoming.orEmpty().filterNot { it.item.key == key })
    }

    private fun show(cards: List<DeckCard>) {
        upcoming = cards
        val top = cards.firstOrNull()?.item
        if (top?.key == reasonKey) return
        reasonKey = top?.key
        reason = null
        reasonJob?.cancel()
        // Never for a favorite; the analyzer runs once the card stayed on top for 300 ms (PRD §2.10).
        if (top != null && !top.isFavorite) {
            reasonJob = viewModelScope.launch {
                delay(REASON_DELAY_MS)
                reason = reviewReason(top)
            }
        }
    }

    private fun notify(next: SessionNotice) {
        // A newer message replaces an unanswered Restore: that batch is no longer offered (SAFE-20).
        (notice as? SessionNotice.Deleted)?.outcome?.notice?.let(cleanupDelete::dismiss)
        notice = next
    }

    private fun savePending(keys: List<String>) {
        pending = keys
        handle[MARKS] = ArrayList(keys)
    }

    private fun savePassed(count: Int) {
        passed = count
        handle[PASSED] = count
    }

    private fun saveHistory(steps: List<UndoStep>): List<UndoStep> {
        // shortcut: saved state keeps the newest 300 undo steps (Binder limit), move the history to Room if users need more.
        val kept = steps.takeLast(MAX_HISTORY)
        handle[UNDO_KEYS] = ArrayList(kept.map { it.key })
        handle[UNDO_KINDS] = ArrayList(kept.map { it.kind.name })
        return kept
    }

    private fun savedHistory(): List<UndoStep> {
        val keys = handle.get<ArrayList<String>>(UNDO_KEYS).orEmpty()
        val kinds = handle.get<ArrayList<String>>(UNDO_KINDS).orEmpty()
        return keys.zip(kinds) { key, kind -> UndoStep(key, DeckDecision.valueOf(kind)) }
    }

    /** Waits for every write queued so far. */
    @VisibleForTesting
    internal suspend fun idle() = writes.withLock {}

    /** Runs [block] after every earlier write, on Main. UNDISPATCHED takes the lock in call order. */
    private fun serial(scope: CoroutineScope, block: suspend () -> Unit): Job =
        scope.launch(Dispatchers.Main.immediate, CoroutineStart.UNDISPATCHED) { writes.withLock { block() } }

    // Last: load() reads the properties above.
    init {
        load()
    }

    private companion object {
        const val SESSION = "sessionId"
        const val PASSED = "passed"
        const val MARKS = "marks"
        const val UNDO_KEYS = "undoKeys"
        const val UNDO_KINDS = "undoKinds"
        const val MAX_HISTORY = 300
        const val LONG_HINTS = 3
        const val REASON_DELAY_MS = 300L
    }
}

/**
 * One card per burst (PRD §2.8), in the order of [items]: the keeper stands for its frames. [swiped] leaves out
 * swiped keys and every burst with a swiped frame (`SwipeSessionViewModel.swift:520-526`).
 */
internal fun deckCards(items: List<MediaItem>, swiped: Set<String>): List<DeckCard> {
    // shortcut: OEM name groups only, the dHash time-run check (PRD §1.3 rule 3) is too slow at deck start; add it when a scan caches burst runs.
    val bursts = BurstGrouping.groups(items) { false }
    val burstOf = HashMap<String, Burst>()
    bursts.forEach { burst -> burst.frames.forEach { burstOf[it.key] = burst } }
    val swipedBursts = bursts.filter { burst -> burst.frames.any { it.key in swiped } }.mapTo(HashSet()) { it.id }
    return items.mapNotNull { item ->
        val burst = burstOf[item.key]
        val hidden = item.key in swiped || burst != null && (burst.keeper.key != item.key || burst.id in swipedBursts)
        if (hidden) null else DeckCard(item, isBurst = burst != null, isMotionPhoto = MediaQueries.isMotionPhoto(item))
    }
}
