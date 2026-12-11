package com.sakshammittal.tidybyte.core.media.monitor

import android.content.ContentResolver
import android.content.Context
import android.database.ContentObserver
import android.net.Uri
import android.provider.MediaStore
import android.util.Log
import com.sakshammittal.tidybyte.core.data.prefs.PrefKeys
import com.sakshammittal.tidybyte.core.data.prefs.Preferences
import com.sakshammittal.tidybyte.core.media.api.AccessRepository
import com.sakshammittal.tidybyte.core.media.api.AssetKeyGuard
import com.sakshammittal.tidybyte.core.media.api.LibraryChange
import com.sakshammittal.tidybyte.core.media.api.LibraryChangeSource
import com.sakshammittal.tidybyte.core.media.api.MediaAccess
import com.sakshammittal.tidybyte.core.media.store.MEDIA_ARGS
import com.sakshammittal.tidybyte.core.media.store.MEDIA_SELECTION
import com.sakshammittal.tidybyte.core.media.store.queryFiles
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * The library change feed (iOS `LibraryChangeMonitor.swift`). A `ContentObserver` on the image and video URIs,
 * debounced to 500 ms, and [sync] on resume both run one refresh:
 *
 * 1. `MediaStore.getVersion()` differs from the saved one: run the key guard, then emit `versionChanged`, then save
 *    the version, unless the guard skipped the re-map ([com.sakshammittal.tidybyte.core.media.api.RemapResult.skipped]).
 * 2. Else `GENERATION_MODIFIED` above the saved generation gives the changed keys, and the key set against the last
 *    known set gives the removed keys on attached volumes (PRD §1.6, SP5).
 *
 * The observer's URIs and flags only trigger a refresh. They are not used as keys: an observer on the `external`
 * URIs can see only `external` URIs, which do not name the key's volume, and a trash is an `IS_TRASHED` update, not a
 * delete, although the item leaves every query. The queries answer both. SP5 checks this on a device.
 */
class MediaStoreChangeMonitor internal constructor(
    resolver: ContentResolver,
    private val index: MediaIndex,
    private val preferences: Preferences,
    private val keyGuard: () -> AssetKeyGuard,
    private val access: AccessRepository,
    scope: CoroutineScope,
    private val io: CoroutineDispatcher,
) : LibraryChangeSource {

    /** [keyGuard] is a provider: the guard reads media, and media takes this monitor. */
    constructor(
        context: Context,
        preferences: Preferences,
        keyGuard: () -> AssetKeyGuard,
        access: AccessRepository,
        scope: CoroutineScope,
    ) : this(context.contentResolver, MediaStoreIndex(context), preferences, keyGuard, access, scope, Dispatchers.IO)

    private val epochState = MutableStateFlow(0)
    override val epoch: StateFlow<Int> = epochState.asStateFlow()

    private val changeFlow = MutableSharedFlow<LibraryChange>(extraBufferCapacity = 16)
    override val changes: SharedFlow<LibraryChange> = changeFlow.asSharedFlow()
    override val accessState = access.state

    // A conflated channel keeps a notification that arrives before the collector starts.
    private val notified = Channel<Unit>(Channel.CONFLATED)
    private val lock = Mutex()

    /** Keys seen by the last refresh in this process. Null until the first one: a cold start reports no removals. */
    // shortcut: the known set lives in memory, so a delete while the process was dead is not in removedKeys (stores
    // still verify keys before use); persist it if SP5 or a consumer needs those removals.
    private var known: Set<String>? = null

    /** The volumes the last refresh read as attached. Null until a refresh compares key sets. */
    private var attachedVolumes: Set<String>? = null

    /** The last version emitted as `versionChanged`, saved or not. */
    private var announcedVersion: String? = null

    internal val observer = object : ContentObserver(null) {
        // minSdk 30: the framework calls this overload first, once per batch.
        override fun onChange(selfChange: Boolean, uris: Collection<Uri>, flags: Int) {
            notified.trySend(Unit)
        }
    }

    init {
        @OptIn(FlowPreview::class)
        scope.launch { notified.receiveAsFlow().debounce(DEBOUNCE_MS).collect { refresh() } }
        for (uri in listOf(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, MediaStore.Video.Media.EXTERNAL_CONTENT_URI)) {
            resolver.registerContentObserver(uri, true, observer)
        }
    }

    override suspend fun sync() = refresh()

    private suspend fun refresh() {
        lock.withLock {
            try {
                withContext(io) { refreshLocked() }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                // The version and generations save last, so the next notification or resume tries again.
                Log.w(TAG, "Library refresh failed", e)
            }
        }
    }

    private suspend fun refreshLocked() {
        val version = index.version()
        // Read before the queries: a row that changes during them is above the saved value and shows up again next time.
        val generations = index.generations()
        if (version != preferences.get(PrefKeys.mediaStoreVersion)) {
            // Stored keys may point at other items now; re-map them before any listener acts on one.
            val remap = keyGuard().onVersionChanged()
            // A skipped re-map keeps the old version saved, so every refresh retries it. Announce the version once
            // per process; after that, report changes from the generations saved under the new version.
            if (!remap.skipped || version != announcedVersion) {
                known = index.keys()
                // Keys on a volume that is detached now are not known, so they come back as changed on remount.
                attachedVolumes = null
                announcedVersion = version
                publish(removed = emptySet(), changed = emptySet(), versionChanged = true)
                if (!remap.skipped) preferences.set(PrefKeys.mediaStoreVersion, version)
                saveGenerations(generations)
                return
            }
        }
        val changed = HashSet<String>()
        for ((volume, generation) in generations) {
            // A volume with no saved generation is new: everything on it counts as changed.
            val saved = preferences.get(PrefKeys.mediaGeneration(volume)) ?: 0L
            if (generation != saved) changed += index.changedSince(volume, saved)
        }
        val current = index.keys()
        // Read after the keys: a volume that detached during the read is not attached for this refresh.
        val attached = generations.keys intersect index.volumes()
        val previous = known
        // A detached volume (an SD card taken out) is not evidence that its files were deleted. Its keys stay known,
        // so they count as removed only once the volume is back and they are still missing.
        val unavailable = previous.orEmpty().filterTo(HashSet()) { it.substringBeforeLast(':') !in attached }
        if (previous != null) changed += current - previous
        // A remounted volume's keys stayed known while it was out. Report them as changed, so a list read while the
        // volume was out (which lacks them) reads them again.
        val wasAttached = attachedVolumes
        if (wasAttached != null && !wasAttached.containsAll(attached)) {
            current.filterTo(changed) { it.substringBeforeLast(':') !in wasAttached }
        }
        changed.retainAll(current)
        // SAFE-17: under partial access a missing key is not a removed key (PRD §1.4).
        val fullAccess = access.state.value.media == MediaAccess.Full
        val removed = if (previous != null && fullAccess) previous - current - unavailable else emptySet()
        saveGenerations(generations)
        known = current + unavailable
        attachedVolumes = attached
        val visibilityChanged = !fullAccess && previous?.any { it !in current && it !in unavailable } == true
        if (removed.isNotEmpty() || changed.isNotEmpty() || visibilityChanged) {
            publish(removed, changed, versionChanged = false, visibilityChanged = visibilityChanged)
        }
    }

    private suspend fun publish(
        removed: Set<String>,
        changed: Set<String>,
        versionChanged: Boolean,
        visibilityChanged: Boolean = false,
    ) {
        val epoch = epochState.value + 1
        epochState.value = epoch
        changeFlow.emit(LibraryChange(epoch, removed, changed, versionChanged, visibilityChanged))
    }

    private suspend fun saveGenerations(generations: Map<String, Long>) {
        for ((volume, generation) in generations) preferences.set(PrefKeys.mediaGeneration(volume), generation)
    }

    private companion object {
        const val TAG = "LibraryChangeMonitor"

        /** iOS `scheduleGenerationBump` (`LibraryChangeMonitor.swift:63`). */
        const val DEBOUNCE_MS = 500L
    }
}

/** The MediaStore reads behind [MediaStoreChangeMonitor]. A seam: Robolectric has no MediaProvider. */
internal interface MediaIndex {
    fun version(): String

    /** `MediaStore.getGeneration` of every external volume. */
    fun generations(): Map<String, Long>

    /** Keys of the visible images and videos on [volume] with `GENERATION_MODIFIED` above [after]. */
    fun changedSince(volume: String, after: Long): Set<String>

    /** Keys of every visible image and video (not pending, not trashed). */
    fun keys(): Set<String>

    /** The attached external volumes, the volume part of a key. */
    fun volumes(): Set<String>
}

/** [MediaIndex] on `MediaStore.Files`. SP5 also verifies provider behavior on a device. */
internal class MediaStoreIndex(private val context: Context) : MediaIndex {
    override fun version(): String = MediaStore.getVersion(context)

    override fun generations(): Map<String, Long> =
        volumes().associateWith { MediaStore.getGeneration(context, it) }

    override fun volumes(): Set<String> = MediaStore.getExternalVolumeNames(context)

    override fun changedSince(volume: String, after: Long) = keys(
        volume,
        "$MEDIA_SELECTION AND ${MediaStore.MediaColumns.GENERATION_MODIFIED} > ?",
        MEDIA_ARGS + after.toString(),
    )

    override fun keys() = keys(MediaStore.VOLUME_EXTERNAL, MEDIA_SELECTION, MEDIA_ARGS)

    private fun keys(volume: String, selection: String, args: List<String>): Set<String> {
        val projection = arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.VOLUME_NAME)
        val keys = HashSet<String>()
        val cursor = context.contentResolver.queryFiles(volume, projection, selection, args)
            ?: throw IllegalStateException("MediaStore index query returned no cursor")
        cursor.use {
            while (it.moveToNext()) keys += "${it.getString(1)}:${it.getLong(0)}"
        }
        return keys
    }
}
