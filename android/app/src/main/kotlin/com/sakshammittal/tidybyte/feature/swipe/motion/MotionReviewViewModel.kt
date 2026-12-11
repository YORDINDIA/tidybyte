package com.sakshammittal.tidybyte.feature.swipe.motion

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.sakshammittal.tidybyte.core.analysis.api.MotionPhotoInfo
import com.sakshammittal.tidybyte.app.navigation.GatedSession
import com.sakshammittal.tidybyte.core.analysis.api.AnalysisEngine
import com.sakshammittal.tidybyte.core.data.db.AssetFingerprint
import com.sakshammittal.tidybyte.core.data.db.DeckDao
import com.sakshammittal.tidybyte.core.media.api.AccessState
import com.sakshammittal.tidybyte.core.media.api.MediaAccess
import com.sakshammittal.tidybyte.core.media.api.DeckDecision
import com.sakshammittal.tidybyte.core.media.api.MediaItem
import com.sakshammittal.tidybyte.core.media.api.MediaRepository
import com.sakshammittal.tidybyte.core.work.compression.CompressionRunner
import java.io.File
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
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
 * [recover] resolves a durable, permission-checked queue; [handoff] can supply ordered keys directly for tests.
 * [start] starts a batch, and [excluded] lists app copies and originals with an existing still.
 */
class MotionReviewViewModel(
    private val handle: SavedStateHandle,
    private val handoff: List<String>?,
    private val media: MediaRepository,
    private val deck: DeckDao,
    private val analysis: AnalysisEngine,
    private val excluded: suspend () -> Set<String>,
    private val start: (List<MediaItem>, Boolean) -> CompressionRunner.Start,
    private val appScope: CoroutineScope,
    private val clock: () -> Long = System::currentTimeMillis,
    private val recover: (suspend () -> List<MediaItem>?)? = null,
    private val access: StateFlow<AccessState>? = null,
    private val preview: (suspend (MediaItem, MotionPhotoInfo) -> File)? = null,
    private val removePreview: suspend (File) -> Unit = {},
) : ViewModel(), GatedSession {
    private val sessionId = UUID.randomUUID().toString()
    private val writes = Mutex()
    private val library = MutableStateFlow<Map<String, MediaItem>>(emptyMap())
    private var order: List<String> = emptyList()
    private var loadRevision = 0

    /** The deck, or null until it loads. */
    private val loaded = MutableStateFlow<MotionReviewDeck?>(null)
    val state: StateFlow<MotionReviewDeck?> = loaded.asStateFlow()

    /** The items by key, for the cards and the grid. */
    val items: StateFlow<Map<String, MediaItem>> = library.asStateFlow()

    /** True while the review grid is open. Kept across rotation. */
    val review: StateFlow<Boolean> = handle.getStateFlow(REVIEWING, false)

    // Unbounded lists never go into SavedStateHandle. Recreated grids seed from durable decisions.
    private val listed = MutableStateFlow<List<String>>(emptyList())

    /** The grid's photos: those listed in this visit that still have a decision (iOS `reviewIds`). */
    val reviewKeys: StateFlow<List<String>> = combine(loaded, listed) { deck, listed ->
        deck?.let { current -> listed.filter { it in current.decisions } }.orEmpty()
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    /** Saving a still keeps the original unless the person opts in to replacement. */
    val deleteOriginals: StateFlow<Boolean> = handle.getStateFlow(DELETE_ORIGINALS, false)

    /** The keys whose image is on screen. Convert needs one (SAFE-02). */
    private val shown = MutableStateFlow<Set<String>>(emptySet())
    val shownKeys: StateFlow<Set<String>> = shown.asStateFlow()

    private val starting = MutableStateFlow(false)
    val startingConversion: StateFlow<Boolean> = starting.asStateFlow()

    private val notes = MutableStateFlow<MotionNotice?>(null)

    /** A message for the screen to show once. */
    val notice: StateFlow<MotionNotice?> = notes.asStateFlow()

    private val failed = MutableStateFlow(false)
    val failedToLoad: StateFlow<Boolean> = failed.asStateFlow()
    private val expired = MutableStateFlow(false)
    val expiredQueue: StateFlow<Boolean> = expired.asStateFlow()
    private val exit = MutableStateFlow(false)
    val confirmExit: StateFlow<Boolean> = exit.asStateFlow()
    override val needsDeletionDecision: Boolean get() = loaded.value?.markedIds?.isNotEmpty() == true

    private val playback = MutableStateFlow<MotionPlayback>(MotionPlayback.Idle)
    val currentPlayback: StateFlow<MotionPlayback> = playback.asStateFlow()
    private var previewJob: Job? = null
    val canPlayMotion: Boolean get() = preview != null

    init {
        reload()
        access?.let { state ->
            viewModelScope.launch {
                state.map { it.media }.distinctUntilChanged().drop(1).collect {
                    clearDisplay()
                    reload()
                }
            }
            viewModelScope.launch {
                media.changes.collect { change ->
                    val affected = library.value.keys.intersect(change.changedKeys + change.removedKeys)
                    if (change.versionChanged) {
                        clearDisplay()
                        reload()
                    } else if (affected.isNotEmpty()) {
                        // Never retain a stale or newly hidden thumbnail while resolving the current queue.
                        clearDisplay()
                        reload()
                    }
                }
            }
        }
    }

    private fun clearDisplay() {
        closePlayback()
        loaded.value = null
        library.value = emptyMap()
        listed.value = emptyList()
        shown.value = emptySet()
        exit.value = false
    }

    fun reload() {
        failed.value = false
        expired.value = false
        val scope = access?.value?.media
        val revision = ++loadRevision
        serialIn(viewModelScope) {
            try {
                val recovered = if (recover != null) recover.invoke() else {
                    val keys = handoff.orEmpty()
                    val items = media.items(keys)
                    keys.mapNotNull(items::get)
                }
                if (revision != loadRevision || access?.value?.media != scope) return@serialIn
                if (recovered == null || scope == MediaAccess.None) {
                    expired.value = true
                    loaded.value = MotionReviewDeck.of(emptyList(), emptyMap())
                    return@serialIn
                }
                load(recovered, scope, revision)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (revision == loadRevision) failed.value = true
            }
        }
    }

    private suspend fun load(candidates: List<MediaItem>, scope: MediaAccess?, revision: Int) {
        val exclude = excluded()
        val allowed = candidates.filterNot { it.key in exclude }
        val found = allowed.associateBy(MediaItem::key)
        val keys = allowed.map(MediaItem::key)
        val stored = deck.fingerprints(keys).associateBy { it.assetKey }
        val previous = deck.decisions(DECK)
        val noLongerReviewable = previous.filter { it.assetKey in exclude }.map { it.assetKey }
        if (noLongerReviewable.isNotEmpty()) deck.remove(noLongerReviewable, DECK)
        val saved = previous.mapNotNull { entry ->
            val item = found[entry.assetKey] ?: return@mapNotNull null
            if (stored[entry.assetKey] != AssetFingerprint.of(item)) return@mapNotNull null
            when (entry.decision) {
                DeckDecision.Convert -> entry.assetKey to true
                DeckDecision.KeepMotion -> entry.assetKey to false
                else -> null
            }
        }.toMap()
        if (revision != loadRevision || access?.value?.media != scope) return
        val current = MotionReviewDeck.of(keys, saved)
        order = keys
        library.value = found
        loaded.value = current
        if (current.ids.isNotEmpty() && (current.isFinished || review.value)) openReview()
    }

    /**
     * The one path for a swipe, a button, an arrow key and TalkBack. Forward is `true` (Convert), backward `false`
     * (Keep the motion). Null when nothing was decided.
     */
    fun decide(convert: Boolean): Job? {
        // While Convert Now checks the marks, nothing may change them.
        if (starting.value) return null
        val current = loaded.value ?: return null
        closePlayback()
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
        if (starting.value) return null
        val current = loaded.value ?: return null
        if (!current.canUndo) return null
        val id = current.ids[current.index - 1]
        loaded.value = current.undo()
        handle[REVIEWING] = false
        return serial { deck.remove(listOf(id), DECK) }
    }

    /** The grid checkbox: flips a decided photo between convert and keep. */
    fun toggle(id: String): Job? {
        if (starting.value) return null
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
        listed.value = before + current.markedIds.filter { it !in before }
        handle[REVIEWING] = true
    }

    override fun requestDeletionReview() { if (needsDeletionDecision) exit.value = true }
    fun cancelExit() { exit.value = false }

    fun playMotion() {
        val extract = preview ?: return
        val key = loaded.value?.current ?: return
        val item = library.value[key] ?: return
        val granted = access?.value?.media
        if (granted == MediaAccess.None) return
        if (playback.value == MotionPlayback.Loading || playback.value is MotionPlayback.Playing) return
        playback.value = MotionPlayback.Loading
        previewJob = viewModelScope.launch {
            var extracted: File? = null
            try {
                val current = media.items(listOf(key))[key]?.takeIf { sameMotionAsset(it, item) }
                val info = current?.let { analysis.motionPhoto(it) }
                if (current == null || info == null || access?.value?.media != granted) {
                    playback.value = MotionPlayback.Failed
                    return@launch
                }
                val file = extract(current, info).also { extracted = it }
                val checked = media.items(listOf(key))[key]
                if (checked != null && loaded.value?.current == key && sameMotionAsset(checked, current) &&
                    access?.value?.media == granted) {
                    playback.value = MotionPlayback.Playing(file)
                } else {
                    playback.value = MotionPlayback.Failed
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                playback.value = MotionPlayback.Failed
            } finally {
                if ((playback.value as? MotionPlayback.Playing)?.file != extracted) deletePreview(extracted)
            }
        }
    }

    fun closePlayback() {
        previewJob?.cancel()
        previewJob = null
        val previous = playback.value
        playback.value = MotionPlayback.Idle
        deletePreview((previous as? MotionPlayback.Playing)?.file)
    }

    private fun deletePreview(file: File?) {
        if (file != null) appScope.launch { removePreview(file) }
    }

    override fun onCleared() {
        closePlayback()
        super.onCleared()
    }

    fun resume() {
        if (starting.value) return
        handle[REVIEWING] = false
    }

    suspend fun discardAndConfirm(): Boolean {
        val marked = loaded.value?.markedIds.orEmpty()
        if (marked.isEmpty()) return true
        return try {
            writes.withLock { deck.remove(marked, DECK) }
            exit.value = false
            true
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            exit.value = false
            notes.value = MotionNotice.PreflightFailed
            false
        }
    }

    /** Start Over: every photo shows again from the first one. Null while Convert Now checks the marks. */
    fun startOver(): Job? {
        if (starting.value) return null
        loaded.value = MotionReviewDeck.of(order, emptyMap())
        listed.value = emptyList()
        handle[REVIEWING] = false
        return serial { deck.removeKinds(listOf(DeckDecision.Convert, DeckDecision.KeepMotion), DECK) }
    }

    /**
     * Convert Now: the marked photos go to the batch. [onStarted] runs only when the batch started (SAFE-03). Any other
     * result keeps the decisions and sets [notice].
     */
    fun convertNow(onStarted: () -> Unit) {
        val marked = loaded.value?.markedIds.orEmpty()
        if (marked.isEmpty() || !starting.compareAndSet(expect = false, update = true)) return
        val expected = library.value
        val replace = deleteOriginals.value
        val granted = access?.value?.media
        viewModelScope.launch {
            try {
                val found = media.items(marked)
                val unchanged = marked.mapNotNull { key ->
                    val before = expected[key] ?: return@mapNotNull null
                    found[key]?.takeIf { sameMotionAsset(it, before) }
                }
                if (unchanged.size != marked.size) {
                    dropUnavailable(marked.toSet() - unchanged.map { it.key }.toSet())
                    return@launch
                }
                val skip = excluded()
                val ready = unchanged.filter { it.key !in skip && analysis.motionPhoto(it) != null }
                if (ready.size != unchanged.size) {
                    dropUnavailable(marked.toSet() - ready.map { it.key }.toSet())
                    return@launch
                }
                // Parsing reads files and can suspend. Recheck the full selection before handing it off.
                val checked = media.items(marked)
                val final = ready.mapNotNull { before ->
                    checked[before.key]?.takeIf { sameMotionAsset(it, before) }
                }
                if (final.size != marked.size) {
                    dropUnavailable(marked.toSet() - final.map { it.key }.toSet())
                    return@launch
                }
                if (access?.value?.media != granted || granted == MediaAccess.None) {
                    notes.value = MotionNotice.PreflightFailed
                    return@launch
                }
                // The marks must still be the ones checked: start nothing that was unmarked meanwhile.
                if (loaded.value?.markedIds.orEmpty().toSet() != marked.toSet()) {
                    notes.value = MotionNotice.PreflightFailed
                    return@launch
                }
                when (val result = start(final, replace)) {
                    CompressionRunner.Start.Started -> onStarted()
                    else -> notes.value = MotionNotice.NotStarted(result)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                notes.value = MotionNotice.PreflightFailed
            } finally {
                starting.value = false
            }
        }
    }

    private fun sameMotionAsset(now: MediaItem, before: MediaItem): Boolean =
        now.generationModified == before.generationModified &&
            now.dateModifiedMs == before.dateModifiedMs &&
            AssetFingerprint.of(now) == AssetFingerprint.of(before)

    private fun dropUnavailable(keys: Set<String>) {
        val current = loaded.value ?: return
        order = order.filterNot { it in keys }
        library.update { it - keys }
        shown.update { it - keys }
        val decisions = current.decisions - keys
        loaded.value = MotionReviewDeck.of(order, decisions)
        serial { deck.remove(keys.toList(), DECK) }
        notes.value = MotionNotice.LibraryChanged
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
        private const val DELETE_ORIGINALS = "motionReview.deleteOriginals"
    }
}

/** A message of the review. The screen shows it once in a snackbar. */
sealed interface MotionNotice {
    /** Convert was pressed on a photo whose image has not shown yet (SAFE-02). */
    data object ConvertOff : MotionNotice
    data object LibraryChanged : MotionNotice
    data object PreflightFailed : MotionNotice

    /** The batch did not start. The decisions stay. */
    data class NotStarted(val result: CompressionRunner.Start) : MotionNotice
}

/** Explicit playback only; a user can retry a failed read without swiping the card. */
sealed interface MotionPlayback {
    data object Idle : MotionPlayback
    data object Loading : MotionPlayback
    data object Failed : MotionPlayback
    data class Playing(val file: File) : MotionPlayback
}
