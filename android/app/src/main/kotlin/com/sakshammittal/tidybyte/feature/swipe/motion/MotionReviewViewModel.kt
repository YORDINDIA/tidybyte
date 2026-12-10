package com.sakshammittal.tidybyte.feature.swipe.motion

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.sakshammittal.tidybyte.core.analysis.api.AnalysisEngine
import com.sakshammittal.tidybyte.core.data.db.AssetFingerprint
import com.sakshammittal.tidybyte.core.data.db.DeckDao
import com.sakshammittal.tidybyte.core.media.api.DeckDecision
import com.sakshammittal.tidybyte.core.media.api.MediaItem
import com.sakshammittal.tidybyte.core.media.api.MediaRepository
import com.sakshammittal.tidybyte.core.work.compression.CompressionRunner
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * The Motion Photo swipe review (AND-34 part 2, iOS `LivePhotoSwipeReviewView`). Forward converts and backward keeps the
 * motion; the screen mirrors both in RTL (SAFE-01). Nothing converts before Convert Now (SAFE-03), and Convert is refused
 * until the photo has shown (SAFE-02). Each decision goes to [deck] under [DECK] in [appScope], so a quit or a process
 * death resumes it (SAFE-13). A decision writes no `swipe_record`.
 *
 * [handoff] holds the keys of the tool, or null when the handoff died with the process. [start] starts a batch, and
 * [excluded] lists the copies this app made, which never convert again.
 */
class MotionReviewViewModel(
    private val handle: SavedStateHandle,
    handoff: List<String>?,
    private val media: MediaRepository,
    private val deck: DeckDao,
    private val analysis: AnalysisEngine,
    private val excluded: suspend () -> Set<String>,
    private val start: (List<MediaItem>, Boolean) -> CompressionRunner.Start,
    private val appScope: CoroutineScope,
    private val clock: () -> Long = System::currentTimeMillis,
) : ViewModel() {
    private val sessionId = UUID.randomUUID().toString()
    private val writes = Mutex()
    private val library = MutableStateFlow<Map<String, MediaItem>>(emptyMap())
    private var order: List<String> = emptyList()

    /** The deck, or null until it loads. */
    private val loaded = MutableStateFlow<MotionReviewDeck?>(null)
    val state: StateFlow<MotionReviewDeck?> = loaded.asStateFlow()

    /** The items by key, for the cards and the grid. */
    val items: StateFlow<Map<String, MediaItem>> = library.asStateFlow()

    /** True while the review grid is open. Kept across rotation. */
    val review: StateFlow<Boolean> = handle.getStateFlow(REVIEWING, false)

    private val listed: StateFlow<List<String>> = handle.getStateFlow(LISTED, emptyList<String>())

    /** The grid's photos: those listed in this visit that still have a decision (iOS `reviewIds`). */
    val reviewKeys: StateFlow<List<String>> = combine(loaded, listed) { deck, listed ->
        deck?.let { current -> listed.filter { it in current.decisions } }.orEmpty()
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    /** The replace switch. On by default, as in the Motion Photos tool. */
    val deleteOriginals: StateFlow<Boolean> = handle.getStateFlow(DELETE_ORIGINALS, true)

    /** The keys whose image is on screen. Convert needs one (SAFE-02). */
    private val shown = MutableStateFlow<Set<String>>(emptySet())
    val shownKeys: StateFlow<Set<String>> = shown.asStateFlow()

    private val notes = MutableStateFlow<MotionNotice?>(null)

    /** A message for the screen to show once. */
    val notice: StateFlow<MotionNotice?> = notes.asStateFlow()

    init {
        serialIn(viewModelScope) { load(handoff.orEmpty()) }
    }

    private suspend fun load(keys: List<String>) {
        val found = media.items(keys)
        order = keys.filter(found::containsKey)
        library.value = found
        val saved = deck.decisions(DECK).mapNotNull { entry ->
            when (entry.decision) {
                DeckDecision.Convert -> entry.assetKey to true
                DeckDecision.KeepMotion -> entry.assetKey to false
                else -> null
            }
        }.toMap()
        loaded.value = MotionReviewDeck.of(order, saved)
    }

    /**
     * The one path for a swipe, a button, an arrow key and TalkBack. Forward is `true` (Convert), backward `false`
     * (Keep the motion). Null when nothing was decided.
     */
    fun decide(convert: Boolean): Job? {
        val current = loaded.value ?: return null
        val id = current.current ?: return null
        if (convert && id !in shown.value) {
            notes.value = MotionNotice.ConvertOff
            return null
        }
        val item = library.value[id] ?: return null
        val next = current.decide(convert)
        loaded.value = next
        if (next.isFinished) openReview()
        return write(item, convert)
    }

    /** Takes back the last decision of this visit. Null when none can be undone. */
    fun undo(): Job? {
        val current = loaded.value ?: return null
        if (!current.canUndo) return null
        val id = current.ids[current.index - 1]
        loaded.value = current.undo()
        handle[REVIEWING] = false
        return serial { deck.remove(listOf(id), DECK) }
    }

    /** The grid checkbox: flips a decided photo between convert and keep. */
    fun toggle(id: String): Job? {
        val current = loaded.value ?: return null
        val convert = current.decisions[id] ?: return null
        val item = library.value[id] ?: return null
        loaded.value = current.toggle(id)
        return write(item, !convert)
    }

    /** Opens the grid, with the photos marked so far listed (iOS `openReview`). */
    fun openReview() {
        val current = loaded.value ?: return
        val before = listed.value
        handle[LISTED] = ArrayList(before + current.markedIds.filter { it !in before })
        handle[REVIEWING] = true
    }

    fun resume() {
        handle[REVIEWING] = false
    }

    /** Discard: the marked photos go back to undecided. */
    fun discard(): Job = serial { deck.removeKinds(listOf(DeckDecision.Convert), DECK) }

    /** Start Over: every photo shows again from the first one. */
    fun startOver(): Job {
        loaded.value = MotionReviewDeck.of(order, emptyMap())
        handle[LISTED] = ArrayList<String>()
        handle[REVIEWING] = false
        return serial { deck.removeKinds(listOf(DeckDecision.Convert, DeckDecision.KeepMotion), DECK) }
    }

    /**
     * Convert Now: the marked photos go to the batch. [onStarted] runs only when the batch started (SAFE-03). Any other
     * result keeps the decisions and sets [notice].
     */
    fun convertNow(onStarted: () -> Unit) {
        val marked = loaded.value?.markedIds.orEmpty()
        viewModelScope.launch {
            val found = media.items(marked)
            val skip = excluded()
            val ready = marked.mapNotNull(found::get).filter { it.key !in skip && analysis.motionPhoto(it) != null }
            if (ready.isEmpty()) return@launch
            when (val result = start(ready, deleteOriginals.value)) {
                CompressionRunner.Start.Started -> onStarted()
                else -> notes.value = MotionNotice.NotStarted(result)
            }
        }
    }

    /** The card of [key] is on screen with its image (SAFE-02). */
    fun setShown(key: String, on: Boolean) {
        shown.update { if (on) it + key else it - key }
    }

    fun setDeleteOriginals(value: Boolean) {
        handle[DELETE_ORIGINALS] = value
    }

    fun dismissNotice() {
        notes.value = null
    }

    private fun write(item: MediaItem, convert: Boolean): Job = serial {
        val decision = if (convert) DeckDecision.Convert else DeckDecision.KeepMotion
        deck.record(DECK, AssetFingerprint.of(item), decision, null, item.relativePath, sessionId, clock())
    }

    /** Store writes run in [appScope] on Main, one at a time, in the order they were asked (as the swipe session does). */
    private fun serial(block: suspend () -> Unit): Job = serialIn(appScope, block)

    private fun serialIn(scope: CoroutineScope, block: suspend () -> Unit): Job =
        scope.launch(Dispatchers.Main.immediate, CoroutineStart.UNDISPATCHED) { writes.withLock { block() } }

    /** Waits for the queued writes and the load. Tests call it; the screen does not need it. */
    internal suspend fun idle() = writes.withLock {}

    companion object {
        /** The saved-deck key. Not the iOS `livePhotos` key: the Android deck keeps its own history. */
        const val DECK = "motionPhotos"

        private const val REVIEWING = "motionReview.reviewing"
        private const val LISTED = "motionReview.listed"
        private const val DELETE_ORIGINALS = "motionReview.deleteOriginals"
    }
}

/** A message of the review. The screen shows it once in a snackbar. */
sealed interface MotionNotice {
    /** Convert was pressed on a photo whose image has not shown yet (SAFE-02). */
    data object ConvertOff : MotionNotice

    /** The batch did not start. The decisions stay. */
    data class NotStarted(val result: CompressionRunner.Start) : MotionNotice
}
