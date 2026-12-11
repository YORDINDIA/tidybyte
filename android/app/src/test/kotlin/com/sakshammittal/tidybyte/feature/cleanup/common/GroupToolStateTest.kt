package com.sakshammittal.tidybyte.feature.cleanup.common

import androidx.lifecycle.SavedStateHandle
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sakshammittal.tidybyte.core.media.api.AccessState
import com.sakshammittal.tidybyte.core.media.api.MediaAccess
import com.sakshammittal.tidybyte.fakes.FakeAccessRepository
import com.sakshammittal.tidybyte.fakes.FakeMediaRepository
import com.sakshammittal.tidybyte.fakes.mediaItem
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** AND-21: what a group tool keeps over its saved groups: today's favorites, keeper changes and the prune. */
@RunWith(AndroidJUnit4::class)
class GroupToolStateTest {
    private val items = (1L..4).map { mediaItem(it) }
    private val saved = SavedGroup.of(MediaGroup("g", items, items[0].key))
    private val media = FakeMediaRepository(items)
    private val access = FakeAccessRepository()
    private val state = GroupToolState(SavedStateHandle())

    private fun live() = state.live(listOf(saved.group())).single()

    private fun adopt(savedAt: Long = 1) = runBlocking {
        state.adopt(savedAt, saved.items, media, access) { Selection.suggested(state.live(listOf(saved.group()))) }
    }

    private fun favorite(id: Long) {
        media.library = media.library.map { if (it.id == id) it.copy(isFavorite = true) else it }
    }

    /** SAFE-05: a photo favorited after the scan is not suggested, and its flag shows in the live groups. */
    @Test
    fun safe05_aFavoriteSinceTheScanIsNotSuggested() {
        favorite(3)
        adopt()
        assertEquals(setOf(items[1].key, items[3].key), state.selection.keys)
        assertTrue(live().items.first { it.id == 3L }.isFavorite)
    }

    /** SAFE-05: a mark leaves when its photo becomes a favorite; a mark the user puts back on it later stays. */
    @Test
    fun safe05_aMarkLeavesWhenItsPhotoBecomesAFavorite() = runBlocking {
        adopt()
        favorite(2)
        state.prune(media, access)
        assertEquals(setOf(items[2].key, items[3].key), state.selection.keys)
        state.select(state.selection.toggle(items[1].key, live()))
        state.prune(media, access)
        assertTrue(items[1].key in state.selection)
    }

    /** SAFE-05, SAFE-17: under partial access the favorite flags are read, but a missing key is not gone. */
    @Test
    fun partialAccessReadsFavoritesButPrunesNothing() = runBlocking {
        access.current.value = AccessState(MediaAccess.Partial, canManageMedia = false, canNotify = false)
        media.library = media.library.filter { it.id != 4L }
        favorite(2)
        adopt()
        assertEquals(4, live().items.size)
        assertEquals(setOf(items[2].key, items[3].key), state.selection.keys)
    }

    /** A read the provider could not answer (a null cursor) does not empty the groups. */
    @Test
    fun anUnansweredReadKeepsTheGroups() = runBlocking {
        adopt()
        media.library = emptyList()
        media.reconciliationUnavailable = true
        state.prune(media, access)
        assertEquals(4, live().items.size)
        media.reconciliationUnavailable = false
        state.prune(media, access)
        assertTrue(state.live(listOf(saved.group())).isEmpty())
    }

    private suspend fun change(removed: Set<String> = emptySet(), changed: Set<String> = emptySet()) {
        media.emitChange(removed, changed)
        state.changed(media.changes.replayCache.single(), media, access)
    }

    /** A library change reads back only the result keys it names: a removal leaves, a restore returns. */
    @Test
    fun aChangeReadsOnlyTheKeysItNames() = runBlocking {
        adopt()
        media.itemReads.clear()
        change(removed = setOf(items[3].key, "external_primary:99"))
        assertEquals(listOf(setOf(items[3].key)), media.itemReads)
        assertEquals(3, live().items.size)
        media.library = media.library + items[3]
        change(changed = setOf(items[3].key))
        assertEquals(4, live().items.size)
        media.itemReads.clear()
        change(changed = setOf("external_primary:99"))
        assertTrue(media.itemReads.isEmpty())
    }

    /** A change after a missed one, or a version change, reads every key again. */
    @Test
    fun aMissedChangeReadsEverything() = runBlocking {
        adopt()
        media.emitChange(removedKeys = setOf(items[3].key))
        media.itemReads.clear()
        change(changed = setOf(items[2].key))
        assertEquals(listOf(items.map { it.key }.toSet()), media.itemReads)
        assertEquals(3, live().items.size)
        media.itemReads.clear()
        media.emitChange(versionChanged = true)
        state.changed(media.changes.replayCache.single(), media, access)
        assertEquals(listOf(items.map { it.key }.toSet()), media.itemReads)
    }

    /** SAFE-06: after the keeper leaves the library, Keep as Best on another photo does not mark the keeper the ladder picked. */
    @Test
    fun safe06_aPickAfterThePrunedKeeperLeavesTheNewKeeperUnmarked() = runBlocking {
        adopt()
        media.library = media.library.filter { it.id != 1L }
        state.prune(media, access)
        val group = live()
        val ladderKeeper = group.keeperKey
        assertTrue(ladderKeeper in state.selection)
        assertTrue(state.selection.deletable(listOf(group)).none { it.key == ladderKeeper })
        val other = group.items.first { it.key != ladderKeeper }
        state.pick(group, other)
        assertFalse(ladderKeeper in state.selection)
        assertFalse(other.key in state.selection)
        assertEquals(1, state.selection.deletable(listOf(live())).size)
    }
}
