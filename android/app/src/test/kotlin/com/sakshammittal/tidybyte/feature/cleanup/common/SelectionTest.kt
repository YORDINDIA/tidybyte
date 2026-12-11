package com.sakshammittal.tidybyte.feature.cleanup.common

import com.sakshammittal.tidybyte.fakes.mediaItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** iOS `SharedSelection.swift` rules (PRD §3.0). */
class SelectionTest {
    private val keeper = mediaItem(1)
    private val favorite = mediaItem(2, isFavorite = true)
    private val plain = mediaItem(3)
    private val group = MediaGroup("g", listOf(keeper, favorite, plain), keeper.key)

    /** SAFE-05: the suggestion marks every non-keeper except favorites. */
    @Test
    fun safe05_favoritesNeverSuggested() {
        val other = MediaGroup("h", listOf(mediaItem(4), mediaItem(5, isFavorite = true)), mediaItem(4).key)
        assertEquals(setOf(plain.key), Selection.suggested(listOf(group, other)).keys)
    }

    /** SAFE-05: the group Select marks a favorite, because that is an explicit tap. */
    @Test
    fun safe05_toggleGroupMarksFavoritesOnExplicitTap() {
        val marked = Selection().toggleGroup(group)
        assertEquals(setOf(favorite.key, plain.key), marked.keys)
        assertTrue(marked.isGroupMarked(group))
        assertEquals(emptySet<String>(), marked.toggleGroup(group).keys)
    }

    /** SAFE-06: the keeper is never marked, by a tap, the group Select, the suggestion or a keeper change. */
    @Test
    fun safe06_keeperNeverMarked() {
        assertFalse(keeper.key in Selection().toggle(keeper.key, group))
        assertFalse(keeper.key in Selection(setOf(keeper.key)).toggleGroup(group))
        assertFalse(keeper.key in Selection.suggested(listOf(group)))
        val changed = Selection.suggested(listOf(group)).keeperChanged(plain.key, keeper.key)
        assertFalse(plain.key in changed)
        assertFalse(keeper.key in changed)
    }

    /** SAFE-06: a keeper change unmarks the old keeper too, even when it still held a mark from before it became the keeper. */
    @Test
    fun safe06_keeperChangeUnmarksTheOldKeeper() {
        val changed = Selection(setOf(keeper.key, plain.key)).keeperChanged(favorite.key, keeper.key)
        assertEquals(setOf(plain.key), changed.keys)
    }

    @Test
    fun aGroupOfOnlyTheKeeperIsNeverMarked() {
        val alone = MediaGroup("solo", listOf(keeper), keeper.key)
        assertFalse(Selection().isGroupMarked(alone))
        assertTrue(Selection().toggleGroup(alone).keys.isEmpty())
    }

    /** SAFE-09: the credited keys leave the selection; the rest stay for a retry. */
    @Test
    fun withoutKeepsTheSurvivors() {
        val selection = Selection(setOf("a", "b", "c")).without(listOf("a", "c"))
        assertEquals(setOf("b"), selection.keys)
    }
}
