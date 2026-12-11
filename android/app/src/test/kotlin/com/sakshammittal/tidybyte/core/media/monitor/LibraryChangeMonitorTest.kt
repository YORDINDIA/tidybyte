package com.sakshammittal.tidybyte.core.media.monitor

import android.content.Context
import android.provider.MediaStore
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.emptyPreferences
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sakshammittal.tidybyte.core.data.prefs.PrefKeys
import com.sakshammittal.tidybyte.core.data.prefs.Preferences
import com.sakshammittal.tidybyte.core.media.api.AccessState
import com.sakshammittal.tidybyte.core.media.api.AssetKeyGuard
import com.sakshammittal.tidybyte.core.media.api.LibraryChange
import com.sakshammittal.tidybyte.core.media.api.MediaAccess
import com.sakshammittal.tidybyte.core.media.api.MediaItem
import com.sakshammittal.tidybyte.core.media.api.RemapResult
import com.sakshammittal.tidybyte.fakes.FakeAccessRepository
import com.sakshammittal.tidybyte.fakes.FakeMediaStore
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import androidx.datastore.preferences.core.Preferences as StorePreferences

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class LibraryChangeMonitorTest {
    private val resolver = ApplicationProvider.getApplicationContext<Context>().contentResolver
    private val preferences = Preferences(MemoryStore())
    private val index = FakeIndex()
    private val events = mutableListOf<String>()
    private val guard = RecordingGuard()
    private val access = FakeAccessRepository()
    private val seen = mutableListOf<LibraryChange>()

    @Test
    fun debounces500ms() = runTest {
        index.put(K1, generation = 1)
        synced(generation = 1)
        val monitor = monitor()
        monitor.sync()
        index.put(K2, generation = 2)
        // Three notifications 200 ms apart: the last at t = 400, so one refresh at t = 900.
        repeat(3) {
            resolver.notifyChange(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, null)
            advanceTimeBy(200)
        }
        advanceTimeBy(299)
        runCurrent()
        assertEquals(emptyList<LibraryChange>(), seen)
        advanceTimeBy(2)
        runCurrent()
        assertEquals(listOf(LibraryChange(1, emptySet(), setOf(K2), versionChanged = false)), seen)
        assertEquals(1, monitor.epoch.value)
    }

    @Test
    fun versionChangeRunsGuardBeforeEmit() = runTest {
        index.put(K1, generation = 3)
        synced(generation = 1)
        index.version = "v2"
        val monitor = monitor()
        monitor.sync()
        runCurrent()
        assertEquals(listOf("guard", "emit"), events)
        // The new version is saved after the guard ran, so a crash in between re-runs the re-map.
        assertEquals("v1", guard.savedVersionDuringRemap)
        assertEquals("v2", preferences.get(PrefKeys.mediaStoreVersion))
        assertEquals(3L, preferences.get(PrefKeys.mediaGeneration(VOLUME)))
        assertEquals(listOf(LibraryChange(1, emptySet(), emptySet(), versionChanged = true)), seen)
        assertEquals(1, monitor.epoch.value)
    }

    @Test
    fun skippedRemapKeepsTheOldVersionAndRetries() = runTest {
        index.put(K1, generation = 3)
        synced(generation = 1)
        index.version = "v2"
        guard.skipped = true
        val monitor = monitor()
        monitor.sync()
        assertEquals("v1", preferences.get(PrefKeys.mediaStoreVersion))
        assertEquals(3L, preferences.get(PrefKeys.mediaGeneration(VOLUME)))

        // Still skipped: the guard runs again, and changes since the new baseline are reported once more.
        index.put(K2, generation = 4)
        monitor.sync()
        guard.skipped = false
        monitor.sync()
        runCurrent()
        assertEquals(listOf("guard", "emit", "guard", "emit", "guard", "emit"), events)
        assertEquals(
            listOf(
                LibraryChange(1, emptySet(), emptySet(), versionChanged = true),
                LibraryChange(2, emptySet(), setOf(K2), versionChanged = false),
                LibraryChange(3, emptySet(), emptySet(), versionChanged = true),
            ),
            seen,
        )
        assertEquals("v2", preferences.get(PrefKeys.mediaStoreVersion))
    }

    @Test
    fun firstSyncCountsAsAVersionChange() = runTest {
        index.put(K1, generation = 1)
        monitor().sync()
        runCurrent()
        assertEquals(listOf("guard", "emit"), events)
        assertEquals("v1", preferences.get(PrefKeys.mediaStoreVersion))
    }

    @Test
    fun generationQueryFindsChanges() = runTest {
        index.put(K1, generation = 3)
        index.put(K2, generation = 7)
        // A volume with no saved generation, such as a new SD card: everything on it is new.
        index.put("$SD:4", generation = 2)
        synced(generation = 5)
        val monitor = monitor()
        monitor.sync()
        runCurrent()
        assertEquals(setOf(VOLUME to 5L, SD to 0L), index.queries.toSet())
        assertEquals(listOf(LibraryChange(1, emptySet(), setOf(K2, "$SD:4"), versionChanged = false)), seen)
        assertEquals(7L, preferences.get(PrefKeys.mediaGeneration(VOLUME)))
        assertEquals(2L, preferences.get(PrefKeys.mediaGeneration(SD)))

        // Nothing changed: no query, no emit, no epoch bump.
        index.queries.clear()
        monitor.sync()
        runCurrent()
        assertEquals(emptyList<Pair<String, Long>>(), index.queries)
        assertEquals(1, seen.size)
        assertEquals(1, monitor.epoch.value)
    }

    @Test
    fun removedKeysFromSetDiff() = runTest {
        listOf(K1, K2, K3).forEach { index.put(it, generation = 1) }
        synced(generation = 1)
        val monitor = monitor()
        // The first refresh of a process only learns the key set: a cold start reports no removals.
        monitor.sync()
        index.rows.remove(K2)
        monitor.sync()
        runCurrent()
        assertEquals(listOf(LibraryChange(1, setOf(K2), emptySet(), versionChanged = false)), seen)
    }

    @Test
    fun nullProviderCursorIsNotAnEmptyIndex() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = FakeMediaStore.install()
        val mediaIndex = MediaStoreIndex(context)
        assertEquals(emptySet<String>(), mediaIndex.keys())

        store.nullCursor = true
        val message = "MediaStore index query returned no cursor"
        assertEquals(message, runCatching { mediaIndex.keys() }.exceptionOrNull()?.message)
        assertEquals(message, runCatching { mediaIndex.changedSince(VOLUME, 0) }.exceptionOrNull()?.message)
    }

    @Test
    fun failedKeyReadDoesNotPublishRemovalsOrAdvanceTheCheckpoint() = runTest {
        index.put(K1, generation = 1)
        index.put(K2, generation = 1)
        synced(generation = 1)
        val monitor = monitor()
        monitor.sync()

        index.rows.remove(K2)
        index.put(K1, generation = 2)
        index.failKeyRead = true
        monitor.sync()
        runCurrent()
        assertEquals(emptyList<LibraryChange>(), seen)
        assertEquals(0, monitor.epoch.value)
        assertEquals(1L, preferences.get(PrefKeys.mediaGeneration(VOLUME)))

        index.failKeyRead = false
        monitor.sync()
        runCurrent()
        assertEquals(listOf(LibraryChange(1, setOf(K2), setOf(K1), versionChanged = false)), seen)
        assertEquals(2L, preferences.get(PrefKeys.mediaGeneration(VOLUME)))
    }

    @Test
    fun detachedVolumeIsNotALibraryRemoval() = runTest {
        listOf(K1, K2, "$SD:4", "$SD:5").forEach { index.put(it, generation = 1) }
        synced(generation = 1)
        preferences.set(PrefKeys.mediaGeneration(SD), 1L)
        val monitor = monitor()
        monitor.sync()

        // The SD card is taken out: its files still exist, so nothing is removed.
        index.detached += SD
        monitor.sync()
        runCurrent()
        assertEquals(emptyList<LibraryChange>(), seen)

        // A real delete on internal storage while the card is out is still reported.
        index.rows.remove(K2)
        monitor.sync()
        runCurrent()
        assertEquals(listOf(LibraryChange(1, setOf(K2), emptySet(), versionChanged = false)), seen)

        // Back in with one file deleted elsewhere: only that file is removed. The other comes back as changed, so a
        // list read while the card was out lists it again.
        index.rows.remove("$SD:5")
        index.detached -= SD
        monitor.sync()
        runCurrent()
        assertEquals(LibraryChange(2, setOf("$SD:5"), setOf("$SD:4"), versionChanged = false), seen.last())
        assertEquals(2, seen.size)

        // Only the refresh that sees the card come back reports its keys.
        index.put(K3, generation = 2)
        monitor.sync()
        runCurrent()
        assertEquals(LibraryChange(3, emptySet(), setOf(K3), versionChanged = false), seen.last())
    }

    @Test
    fun cardRemountedAfterAVersionChangeComesBackAsChanged() = runTest {
        listOf(K1, "$SD:4").forEach { index.put(it, generation = 1) }
        synced(generation = 1)
        preferences.set(PrefKeys.mediaGeneration(SD), 1L)
        val monitor = monitor()
        monitor.sync()

        index.detached += SD
        index.version = "v2"
        monitor.sync()
        index.detached -= SD
        monitor.sync()
        runCurrent()
        assertEquals(
            listOf(
                LibraryChange(1, emptySet(), emptySet(), versionChanged = true),
                LibraryChange(2, emptySet(), setOf("$SD:4"), versionChanged = false),
            ),
            seen,
        )
    }

    @Test
    fun volumeDetachingDuringTheKeyReadIsNotALibraryRemoval() = runTest {
        listOf(K1, "$SD:4").forEach { index.put(it, generation = 1) }
        synced(generation = 1)
        preferences.set(PrefKeys.mediaGeneration(SD), 1L)
        val monitor = monitor()
        monitor.sync()

        // Generations still list the card, but it is gone by the time the keys are read.
        index.detachOnKeyRead = SD
        monitor.sync()
        runCurrent()
        assertEquals(emptyList<LibraryChange>(), seen)
    }

    /** SAFE-17: under partial access a missing key is not a removed key (PRD §1.4). */
    @Test
    fun partialAccessInvalidatesVisibilityWithoutReportingDeletedKeys() = runTest {
        access.current.value = AccessState(MediaAccess.Partial, canManageMedia = false, canNotify = false)
        listOf(K1, K2).forEach { index.put(it, generation = 1) }
        synced(generation = 1)
        val monitor = monitor()
        monitor.sync()
        index.rows.remove(K2)
        monitor.sync()
        runCurrent()
        assertEquals(listOf(LibraryChange(1, emptySet(), emptySet(), versionChanged = false, visibilityChanged = true)), seen)
    }

    private suspend fun synced(generation: Long) {
        preferences.set(PrefKeys.mediaStoreVersion, "v1")
        preferences.set(PrefKeys.mediaGeneration(VOLUME), generation)
    }

    private fun TestScope.monitor(): MediaStoreChangeMonitor {
        val io = StandardTestDispatcher(testScheduler)
        val monitor = MediaStoreChangeMonitor(resolver, index, preferences, { guard }, access, backgroundScope, io)
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            monitor.changes.collect {
                events += "emit"
                seen += it
            }
        }
        return monitor
    }

    private inner class RecordingGuard : AssetKeyGuard {
        var savedVersionDuringRemap: String? = null
        var skipped = false

        override suspend fun verify(items: Collection<MediaItem>) = emptySet<String>()

        override suspend fun onVersionChanged(): RemapResult {
            events += "guard"
            savedVersionDuringRemap = preferences.get(PrefKeys.mediaStoreVersion)
            return RemapResult(remapped = 0, dropped = 0, skipped = skipped)
        }
    }

    /** Rows as key to `GENERATION_MODIFIED`; a volume's generation is its newest row. */
    private class FakeIndex : MediaIndex {
        var version = "v1"
        var failKeyRead = false
        var detachOnKeyRead: String? = null
        val detached = mutableSetOf<String>()
        val rows = mutableMapOf<String, Long>()
        val queries = mutableListOf<Pair<String, Long>>()

        fun put(key: String, generation: Long) {
            rows[key] = generation
        }

        override fun version() = version

        override fun generations() = rows.entries.groupBy({ it.key.substringBefore(':') }, { it.value })
            .mapValues { it.value.max() }.filterKeys { it !in detached }

        override fun changedSince(volume: String, after: Long): Set<String> {
            queries += volume to after
            return rows.filter { it.key.startsWith("$volume:") && it.value > after }.keys
        }

        override fun keys(): Set<String> {
            check(!failKeyRead) { "MediaStore index query returned no cursor" }
            detachOnKeyRead?.let { detached += it }
            return rows.keys.filterTo(HashSet()) { it.substringBefore(':') !in detached }
        }

        override fun volumes() = rows.keys.mapTo(HashSet()) { it.substringBefore(':') } - detached
    }

    /** DataStore in memory, so the test runs on virtual time only. */
    private class MemoryStore : DataStore<StorePreferences> {
        private val state = MutableStateFlow(emptyPreferences())
        override val data = state

        override suspend fun updateData(transform: suspend (t: StorePreferences) -> StorePreferences) =
            transform(state.value).also { state.value = it }
    }

    private companion object {
        const val VOLUME = "external_primary"
        const val SD = "1234-5678"
        const val K1 = "$VOLUME:1"
        const val K2 = "$VOLUME:2"
        const val K3 = "$VOLUME:3"
    }
}
