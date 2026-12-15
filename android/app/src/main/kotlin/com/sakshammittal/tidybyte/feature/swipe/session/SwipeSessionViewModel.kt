package com.sakshammittal.tidybyte.feature.swipe.session

import androidx.annotation.VisibleForTesting
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.sakshammittal.tidybyte.app.navigation.GatedSession
import com.sakshammittal.tidybyte.core.data.api.CleanupKind
import com.sakshammittal.tidybyte.core.data.api.DeletionNotice
import com.sakshammittal.tidybyte.core.data.db.AssetFingerprint
import com.sakshammittal.tidybyte.core.data.db.DeckDao
import com.sakshammittal.tidybyte.core.data.db.MoveDao
import com.sakshammittal.tidybyte.core.data.db.MoveState
import com.sakshammittal.tidybyte.core.data.db.PendingMove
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
import com.sakshammittal.tidybyte.core.media.burst.BurstGrouping
import com.sakshammittal.tidybyte.core.media.delete.CleanupDeleteFlow
import com.sakshammittal.tidybyte.core.media.delete.DeleteOutcome
import com.sakshammittal.tidybyte.core.platform.SavedKeys
import com.sakshammittal.tidybyte.feature.swipe.album.picturesFolders
import com.sakshammittal.tidybyte.feature.swipe.deck.DeckAction
import com.sakshammittal.tidybyte.feature.swipe.deck.DeckCard
import com.sakshammittal.tidybyte.feature.swipe.decks.WorstShotsInvalidated
import com.sakshammittal.tidybyte.feature.swipe.decks.WorstShotsScanner
import com.sakshammittal.tidybyte.feature.swipe.decks.traceWorstShots
import com.sakshammittal.tidybyte.feature.swipe.decks.worstShotCandidates
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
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

/** Where the session goes when it ends. */
enum class ExitTarget { Home, Cleanup }

/**
 * Why the exit dialog is open. After Back, a tab tap or a parked link, "Delete N items" stays on the session so the
 * Restore snackbar shows; after a completion button it leaves for [target] (`SessionCompletionView.swift:275-284`).
 */
enum class ExitReason(val target: ExitTarget, val leavesAfterDelete: Boolean) {
    Back(ExitTarget.Home, false),
    Home(ExitTarget.Home, true),
    Cleanup(ExitTarget.Cleanup, true),
}

/** The completion screen's stats (`SessionStats`, `SwipeSessionViewModel.swift:5-13`). [deleted] counts credited trashes only. */
data class SessionStats(val kept: Int = 0, val filed: Int = 0, val skipped: Int = 0, val deleted: Int = 0, val deletedBytes: Long = 0) {
    val acted: Boolean get() = kept + filed + deleted > 0
}

/** A message for the session's snackbar. Plain classes, so the same text twice shows twice. */
sealed interface SessionNotice {
    data object CantUndo : SessionNotice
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
    private val worstShots: WorstShotsScanner? = null,
    private val preparation: SwipeDeckPreparation? = null,
) : ViewModel(), GatedSession {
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
    var pending by mutableStateOf(SavedKeys.unpack(handle.get<Any>(MARKS)))
        private set

    var history by mutableStateOf(savedHistory())
        private set

    /** This session's queued moves: the completion screen's moves block. */
    val sessionMoves: StateFlow<List<PendingMove>> =
        moves.observeQueuedInSession(sessionId).stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    /** The card waiting on top for the album picker (PRD §2.6). */
    var albumFor by mutableStateOf<MediaItem?>(null)
        private set

    /** The album picker's `Pictures` folders: one library read per epoch, null until the first Album decision loads them. */
    var albumFolders by mutableStateOf<List<String>?>(null)
        private set
    var albumReadFailed by mutableStateOf(false)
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
    var deletionLookupUnavailable by mutableStateOf(false)
        private set

    var exitDialog by mutableStateOf<ExitReason?>(null)
        private set

    /** Set once: the screen navigates there. */
    var exitTo by mutableStateOf<ExitTarget?>(null)
        private set

    /** The Exit button with marks shows the completion screen before the deck runs out (iOS `endSession`). */
    var reviewing by mutableStateOf(handle[REVIEWING] ?: false)
        private set

    var stats by mutableStateOf(savedStats())
        private set

    /** A Custom deck whose handoff list is gone (process death): nothing can rebuild it. */
    var handoffLost by mutableStateOf(false)
        private set

    /** Worst Shots scoring progress, 0 to 1; null when no scan runs (PRD §2.12). */
    var analysisProgress by mutableStateOf<Float?>(null)
        private set

    /** The library or access changed during Worst Shots analysis; the deck remains empty until retry. */
    var libraryChanged by mutableStateOf(false)
        private set

    /** Failure is distinct from an empty, successfully analyzed library. */
    var analysisFailed by mutableStateOf(false)
        private set

    /** "Keep for Later" in a saved deck: the marks no longer block an exit or a deep link (`SwipeSessionViewModel.swift:104-108`). */
    private var savedForLater by mutableStateOf(handle[LATER] ?: false)

    override val needsDeletionDecision: Boolean get() = pending.isNotEmpty() && !(savedForLater && deckKey != null)

    /**
     * The completion screen: the cards ran out after a decision or with marks, or the Exit button asked for it. A
     * Custom deck lost to process death shows its own panel unless marks still wait for a decision.
     */
    val showCompletion: Boolean
        get() = !libraryChanged && !analysisFailed &&
            (reviewing || upcoming?.isEmpty() == true && (pending.isNotEmpty() || passed > 0 && !handoffLost))

    /** The album picker's partial-access message (PRD §2.6). */
    val partialAccess: Boolean get() = access.state.value.media == MediaAccess.Partial

    val canUndo: Boolean get() = history.isNotEmpty() && !committing && !reversing && !undoing && albumFor == null

    /** A saved deck with nothing left that Start Over can refill (`SwipeSessionViewModel.swift:118-121`). */
    val canStartOver: Boolean
        get() = deckKey != null && filter != SwipeFilter.NotSwipedYet && filter != SwipeFilter.LargestFirst &&
            baseCount > 0 && upcoming?.isEmpty() == true

    private val writes = Mutex()
    // Only the saved undo history needs a lookup. Avoid indexing the entire library on every start.
    private val undoCards = mutableMapOf<String, DeckCard>()
    private var customCache: List<String>? = null

    /** The scored Worst Shots deck. [load] fills it before [loadNow] reads it, as [customCache] does for Custom. */
    private var worstCards: List<DeckCard>? = null
    private var worstLoad: Job? = null
    private var marksRestored = false

    /** A saved deck's marks from earlier sessions: Room holds them, so a long list leaves them out of saved state. */
    private val restoredMarks = HashSet<String>()
    private var reasonKey: String? = null
    private var reasonJob: Job? = null
    private var foldersEpoch: Int? = null
    private var foldersJob: Job? = null

    /** Folders picked this session: a New Album shows in the next picker before its move applies. */
    private val pickedFolders = mutableListOf<String>()

    /** Builds the deck again: the first load, Try Again. */
    fun load(): Job {
        if (filter != SwipeFilter.WorstShots) {
            upcoming = null
            analysisFailed = false
            return serial(viewModelScope) { loadOrShowRetry() }
        }
        // Coalesce repeat taps. Scoring never holds the lock used for commit/leave.
        worstLoad?.takeIf { it.isActive }?.let { return it }
        upcoming = null
        worstCards = null
        libraryChanged = false
        analysisFailed = false
        return viewModelScope.launch {
            try {
                traceWorstShots("WorstShots.loadDeck") { scoreWorstShots() }
            } catch (e: CancellationException) {
                throw e
            } catch (_: WorstShotsInvalidated) {
                libraryChanged = true
                clearWorstDeck()
            } catch (_: Exception) {
                analysisFailed = true
                clearWorstDeck()
            } finally {
                analysisProgress = null
            }
        }.also { worstLoad = it }
    }

    fun decide(item: MediaItem, action: DeckAction): Job? = when (action) {
        // The deck parks the card; the picker decides (PRD §2.6).
        DeckAction.Album -> null.also {
            albumFor = item
            loadAlbumFolders()
        }
        DeckAction.Delete -> mark(item)
        DeckAction.Keep -> settle(item, DeckDecision.Keep, SwipeDecision.Kept, null)
        DeckAction.Skip -> settle(item, DeckDecision.Skip, SwipeDecision.Skipped, null)
    }

    /** A folder from the picker; it goes first in the recents (`AlbumPickerSheet.swift:324-328`). */
    fun pickAlbum(relativePath: String): Job? {
        val item = albumFor ?: return null
        albumFor = null
        val recents = (listOf(relativePath) + settings.value?.recentAlbumIds.orEmpty()).distinctBy { it.lowercase() }.take(MAX_RECENTS)
        appScope.launch { preferences.set(PrefKeys.recentAlbumIds, recents.joinToString("\n")) }
        pickedFolders += relativePath
        albumFolders = albumFolders?.let { picturesFolders(it + relativePath) }
        return settle(item, DeckDecision.Album, SwipeDecision.AddedToAlbum, relativePath)
    }

    /** "Keep Without Album" counts as a keep (`SwipeSessionViewModel.swift:642-652`). */
    fun keepWithoutAlbum(): Job? {
        val item = albumFor ?: return null
        albumFor = null
        return settle(item, DeckDecision.Keep, SwipeDecision.Kept, null)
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
                    rewind(key, step.kind)
                    serial(appScope) { deckKey?.let { deck.remove(listOf(key), it) } }
                }
            }
            DeckDecision.Album -> undoAlbum(key)
            else -> {
                history = saveHistory(history.dropLast(1))
                rewind(key, step.kind)
                serial(appScope) {
                    deck.deleteRecords(listOf(key))
                    deckKey?.let { deck.remove(listOf(key), it) }
                }
            }
        }
    }

    /**
     * "Delete N items" (PRD §2.5 step 4): what is still marked goes to the trash, then the session's moves apply (trash
     * first, §2.6). Failed keys stay marked (SAFE-08, SAFE-09).
     */
    fun commit(): Job? {
        if (committing || pending.isEmpty()) return null
        val reason = exitDialog
        exitDialog = null
        deletionError = null
        deletionLookupUnavailable = false
        committing = true
        return serial(appScope) {
            try {
                commitNow()
            } finally {
                committing = false
            }
            // iOS leaves only once nothing is pending: a declined or failed batch keeps the user here. commitNow applied the moves.
            if (reason?.leavesAfterDelete == true && pending.isEmpty()) leave(reason.target, applyMoves = false)
        }
    }

    /** The snackbar's Restore: that batch only (SAFE-20). */
    fun restore(notice: DeletionNotice): Job = appScope.launch { cleanupDelete.restore(notice) }

    fun dismissDeletion(notice: DeletionNotice) = cleanupDelete.dismiss(notice)

    fun dismissError() {
        deletionError = null
        deletionLookupUnavailable = false
    }

    /** The screen showed [shown]. A newer notice stays. */
    fun consume(shown: SessionNotice) {
        if (notice === shown) notice = null
    }

    /** Back, predictive back, a tab tap or a parked deep link (SAFE-15, SWIPE-02): marks wait for the exit dialog. */
    fun back() {
        if (committing) return
        if (needsDeletionDecision) requestDeletionReview() else leave(ExitTarget.Home)
    }

    override fun requestDeletionReview() {
        if (!committing) exitDialog = ExitReason.Back
    }

    /** The toolbar Exit button: with marks, the completion screen reviews them first (`SwipeSessionView.swift:160-172`). */
    fun requestExit() {
        if (committing) return
        if (pending.isEmpty()) leave(ExitTarget.Home) else saveReviewing(true)
    }

    /** "Start Another Session" and "Go to Cleanup Tools": undecided marks open the exit dialog first. */
    fun finish(target: ExitTarget) {
        if (committing) return
        if (needsDeletionDecision) exitDialog = if (target == ExitTarget.Cleanup) ExitReason.Cleanup else ExitReason.Home else leave(target)
    }

    /** "Resume Session": back to the cards that remain. */
    fun resume() {
        if (upcoming.orEmpty().isNotEmpty()) saveReviewing(false)
    }

    fun cancelExit() {
        exitDialog = null
    }

    /** The marks stay in the saved deck; its home card shows "N marked" (PRD §2.5 step 7). */
    fun keepForLater() {
        if (deckKey == null) return
        savedForLater = true
        handle[LATER] = true
        leave(exitDialog?.target ?: ExitTarget.Home)
    }

    /** "Keep All Items" (PRD §2.5 step 6): only the marks this session shows; hidden ones stay (SAFE-17). */
    fun keepAll() {
        val target = exitDialog?.target ?: ExitTarget.Home
        unmark(pending)
        leave(target)
    }

    /** The completion screen's "Keep All Items": the marks go, the session stays. */
    fun discardMarks() {
        unmark(pending)
    }

    /** The Review Marked Items grid: unchecked marks go; the cards do not return this session (`applyDeletionReview`). */
    fun unmark(keys: Collection<String>) {
        val gone = keys.toSet() intersect pending.toSet()
        if (gone.isEmpty()) return
        savePending(pending.filterNot { it in gone })
        // Nothing left to retry: the "Deletion Error" banner goes with the last mark.
        if (pending.isEmpty()) dismissError()
        gone.forEach(undoCards::remove)
        history = saveHistory(history.filterNot { it.kind == DeckDecision.Marked && it.key in gone })
        serial(appScope) { deckKey?.let { deck.remove(gone, it) } }
    }

    /**
     * The completion screen with nothing left to decide counts once as a successful action (PRD §6.2,
     * `SessionCompletionView.swift:229-262`), and only when something was kept, filed or deleted.
     */
    fun completionShown() {
        if (pending.isNotEmpty() || handle.get<Boolean>(RECORDED) == true || !stats.acted) return
        handle[RECORDED] = true
        appScope.launch {
            // shortcut: the prompt UI is AND-42; until then an earned milestone waits in pendingReviewMilestone, as after an early exit on iOS.
            if (preferences.recordSuccessfulAction(clock())) preferences.set(PrefKeys.pendingReviewMilestone, true)
        }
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
            saveReviewing(false)
            loadOrShowRetry()
        }
    }

    fun zoomHintShown() {
        appScope.launch { preferences.set(PrefKeys.hasSeenZoomHint, true) }
    }

    private suspend fun loadOrShowRetry() {
        try {
            loadNow()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            analysisFailed = true
        }
    }

    private suspend fun loadNow(isCurrent: () -> Boolean = { true }) {
        val (all, cards) = cards()
        val decided = deckKey?.let { deck.decisions(it) }.orEmpty()
        if (!isCurrent()) throw WorstShotsInvalidated()
        // A restored history may include already swiped cards, absent from the visible deck.
        val saved = history.mapTo(HashSet()) { it.key }
        val restored = if (saved.isEmpty()) emptyMap() else withContext(Dispatchers.Default) {
            all.asSequence().filter { it.item.key in saved }.associateBy { it.item.key }
        }
        if (!isCurrent()) throw WorstShotsInvalidated()
        undoCards.clear()
        undoCards.putAll(restored)
        baseCount = cards.size
        if (deckKey != null && !marksRestored) {
            val marked = decided.filter { it.decision == DeckDecision.Marked }.map { it.assetKey }
            if (!restoreSavedMarks(marked, isCurrent)) {
                analysisFailed = true
                return
            }
            marksRestored = true
        }
        if (!isCurrent()) throw WorstShotsInvalidated()
        if (decided.isEmpty() && pending.isEmpty()) {
            show(cards)
        } else {
            val marks = pending
            val visible = withContext(Dispatchers.Default) {
                val hidden = decided.mapTo(HashSet()) { it.assetKey }.apply { addAll(marks) }
                cards.filterNot { it.item.key in hidden }
            }
            if (!isCurrent()) throw WorstShotsInvalidated()
            show(visible)
        }
    }

    fun retryAlbumFolders() {
        if (albumFor != null && albumReadFailed) loadAlbumFolders()
    }

    /** Read once per library version. A failed query is eligible for retry. */
    private fun loadAlbumFolders() {
        val epoch = media.epoch.value
        if (epoch == foldersEpoch) return
        foldersEpoch = epoch
        foldersJob?.cancel()
        albumReadFailed = false
        albumFolders = null
        foldersJob = viewModelScope.launch {
            try {
                albumFolders = picturesFolders(media.albums().map { it.relativePath } + pickedFolders)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                foldersEpoch = null
                albumReadFailed = true
            }
        }
    }

    private fun clearWorstDeck() {
        worstCards = null
        undoCards.clear()
        baseCount = 0
        show(emptyList())
    }

    /** Scope both cache use and deck publication to the same library/access snapshot. */
    private suspend fun scoreWorstShots() = coroutineScope {
        val scanner = checkNotNull(worstShots)
        val epoch = media.epoch.value
        val mediaAccess = access.state.value.media
        var permissionChanged = false
        val permissionWatch = launch(start = CoroutineStart.UNDISPATCHED) {
            access.state.collect { if (it.media != mediaAccess) permissionChanged = true }
        }
        fun isCurrent() = !permissionChanged && mediaAccess != MediaAccess.None &&
            access.state.value.media == mediaAccess && media.epoch.value == epoch
        try {
            if (!isCurrent()) throw WorstShotsInvalidated()
            val cards = traceWorstShots("WorstShots.query") {
                withContext(Dispatchers.Default) { deckCards(media.query(MediaQueries.photos), emptySet()) }
            }
            analysisProgress = 0f
            val worst = scanner.scan(worstShotCandidates(cards), full = mediaAccess == MediaAccess.Full, isCurrent = ::isCurrent) {
                analysisProgress = it
            }
            val byKey = cards.associateBy { it.item.key }
            writes.withLock {
                if (!isCurrent()) throw WorstShotsInvalidated()
                worstCards = worst.mapNotNull { byKey[it.item.key] }
                loadNow(::isCurrent)
            }
        } finally {
            permissionWatch.cancel()
        }
    }

    /** Every card the filter yields, then the ones Not Swiped Yet and Largest First still show. */
    private suspend fun cards(): Pair<List<DeckCard>, List<DeckCard>> {
        if (filter == SwipeFilter.WorstShots) return worstCards.orEmpty().let { it to it }
        val unswiped = filter == SwipeFilter.NotSwipedYet || filter == SwipeFilter.LargestFirst
        val swiped = if (unswiped) deck.swipedKeys().toHashSet() else emptySet()
        preparation?.take(filter, swiped)?.let { return it }
        val items = when (filter) {
            is SwipeFilter.Custom -> {
                // The handoff gives its list once; Try Again and Start Over reuse it. Null: it died with the process.
                val keys = customCache ?: (customKeys(filter.handoffKey) ?: emptyList<String>().also { handoffLost = true }).also { customCache = it }
                val found = media.items(keys)
                keys.mapNotNull(found::get)
            }
            else -> media.queryForReconciliation(checkNotNull(filter.toQuery()), emptyList())
                ?: error("MediaStore could not read the swipe deck")
        }
        return withContext(Dispatchers.Default) { allAndUnswipedCards(items, swiped) }
    }

    /** A saved deck's marks come back once per session (`SwipeSessionViewModel.swift:380-404`). */
    private suspend fun restoreSavedMarks(marked: List<String>, isCurrent: () -> Boolean): Boolean {
        if (marked.isEmpty()) return true
        val found = media.itemsForReconciliation(marked) ?: return false
        if (!isCurrent()) throw WorstShotsInvalidated()
        // Partial access hides files that still exist: only full access proves a file is gone (SAFE-17).
        if (access.state.value.media == MediaAccess.Full) deck.removeEverywhere(marked.filterNot { it in found })
        if (!isCurrent()) throw WorstShotsInvalidated()
        // Older than this session's marks, which saved state kept through a process death.
        val back = marked.filter { it in found && it !in pending }
        restoredMarks += back
        savePending(back + pending)
        return true
    }

    private fun mark(item: MediaItem): Job {
        advance(item, DeckDecision.Marked)
        // A new mark needs a decision again (`SwipeSessionViewModel.swift:570`).
        savedForLater = false
        handle[LATER] = false
        restoredMarks -= item.key
        savePending(pending - item.key + item.key)
        // No snackbar: a delete swipe is the most common action, and a banner over the next card hid its badges
        // (Favorite among them). Undo stays in the action row.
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
                rewind(key, DeckDecision.Album)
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
            val now = media.itemsForReconciliation(keys) ?: run {
                deletionLookupUnavailable = true
                return
            }
            val prints = deck.fingerprints(keys).associateBy { it.assetKey }
            // The reference is the file as it was marked, so a changed file never reaches the trash (PRD §1.1).
            val marked = keys.mapNotNull { key ->
                val fp = prints[key] ?: return@mapNotNull null
                now[key]?.copy(sizeBytes = fp.sizeBytes, dateTakenMs = fp.dateTakenMs, displayName = fp.displayName, mimeType = fp.mimeType)
            }
            val unchecked = keys.filter { it in now && it !in prints }
            val gone = if (access.state.value.media == MediaAccess.Full) keys.filter { it !in now } else emptyList()
            val outcome = cleanupDelete.delete(CleanupKind.Swipe, marked)
            saveStats(stats.copy(deleted = stats.deleted + outcome.credited.size, deletedBytes = stats.deletedBytes + outcome.credited.sumOf { it.sizeBytes }))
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

    private fun leave(target: ExitTarget, applyMoves: Boolean = true) {
        exitDialog = null
        // Any exit applies this session's moves (PRD §2.6).
        if (applyMoves) serial(appScope) { mutations.applyPendingMoves(sessionId) }
        exitTo = target
    }

    private fun advance(item: MediaItem, kind: DeckDecision) {
        val cards = upcoming.orEmpty()
        // The normal case advances one card. Avoid copying all remaining cards on each gesture.
        val card = cards.firstOrNull { it.item.key == item.key }
        if (card != null) undoCards[item.key] = card
        val remaining = if (card != null && card === cards.first()) {
            cards.subList(1, cards.size)
        } else {
            cards.filterNot { it.item.key == item.key }
        }
        show(remaining)
        savePassed(passed + 1)
        history = saveHistory(history + UndoStep(item.key, kind))
        count(kind, 1)
    }

    /** The undone card goes back on top; the deck flies it home with `SwipeMotion.undoReturn`. */
    private fun rewind(key: String, kind: DeckDecision) {
        count(kind, -1)
        savePassed(maxOf(0, passed - 1))
        val card = undoCards.remove(key) ?: return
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
        // Packed at 9 bytes a mark (Binder limit), so a session's own marks fit even at 25,000. Past MAX_SAVED_MARKS the
        // restored marks stay out as well: restoreSavedMarks reads them from Room again.
        handle[MARKS] = SavedKeys.pack(if (keys.size <= MAX_SAVED_MARKS) keys else keys.filterNot { it in restoredMarks })
    }

    private fun savePassed(count: Int) {
        passed = count
        handle[PASSED] = count
    }

    private fun saveReviewing(on: Boolean) {
        reviewing = on
        handle[REVIEWING] = on
    }

    private fun count(kind: DeckDecision, by: Int) {
        saveStats(
            when (kind) {
                DeckDecision.Keep -> stats.copy(kept = stats.kept + by)
                DeckDecision.Album -> stats.copy(filed = stats.filed + by)
                DeckDecision.Skip -> stats.copy(skipped = stats.skipped + by)
                else -> return
            },
        )
    }

    private fun saveStats(next: SessionStats) {
        stats = next
        handle[STATS] = longArrayOf(next.kept.toLong(), next.filed.toLong(), next.skipped.toLong(), next.deleted.toLong(), next.deletedBytes)
    }

    private fun savedStats(): SessionStats {
        val s = handle.get<LongArray>(STATS) ?: return SessionStats()
        return SessionStats(s[0].toInt(), s[1].toInt(), s[2].toInt(), s[3].toInt(), s[4])
    }

    private fun saveHistory(steps: List<UndoStep>): List<UndoStep> {
        // shortcut: saved state keeps the newest 300 undo steps (Binder limit), move the history to Room if users need more.
        val kept = steps.takeLast(MAX_HISTORY)
        if (steps.size > MAX_HISTORY) undoCards.remove(steps.first().key)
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
        const val REVIEWING = "reviewing"
        const val LATER = "savedForLater"
        const val STATS = "stats"
        const val RECORDED = "recordedSuccess"
        const val MAX_RECENTS = 5
        const val MAX_HISTORY = 300
        const val MAX_SAVED_MARKS = 5_000
        const val REASON_DELAY_MS = 300L
    }
}

/**
 * One card per burst (PRD §2.8), in the order of [items]: the keeper stands for its frames. [swiped] leaves out
 * swiped keys and every burst with a swiped frame (`SwipeSessionViewModel.swift:520-526`).
 */
internal fun deckCards(items: List<MediaItem>, swiped: Set<String>): List<DeckCard> = allAndUnswipedCards(items, swiped).second

/** [deckCards] without and with [swiped], from one burst grouping. */
internal fun allAndUnswipedCards(items: List<MediaItem>, swiped: Set<String>): Pair<List<DeckCard>, List<DeckCard>> {
    val (cards, bursts) = groupCards(items)
    return cards to unswipedCards(cards, bursts, swiped)
}

/** Keep a burst's frame keys so a later review decision on any frame hides its cover. */
internal fun groupCards(items: List<MediaItem>): Pair<List<DeckCard>, Map<String, List<String>>> {
    // shortcut: OEM name groups only, add the dHash check once scans cache time runs.
    val bursts = BurstGrouping.namedGroups(items)
    val frames = bursts.associate { it.keeper.key to it.frames.map(MediaItem::key) }
    val hidden = HashSet<String>()
    frames.forEach { (keeper, keys) -> keys.filterTo(hidden) { it != keeper } }
    val cards = ArrayList<DeckCard>(items.size)
    for (item in items) {
        val key = if (frames.isEmpty()) null else item.key
        if (key in hidden) continue
        cards += DeckCard(item, isBurst = key in frames, isMotionPhoto = MediaQueries.isMotionPhoto(item))
    }
    return cards to frames
}

internal fun unswipedCards(cards: List<DeckCard>, bursts: Map<String, List<String>>, swiped: Set<String>): List<DeckCard> {
    if (swiped.isEmpty()) return cards
    return cards.filterNot {
        val key = it.item.key
        key in swiped || bursts[key]?.any(swiped::contains) == true
    }
}
