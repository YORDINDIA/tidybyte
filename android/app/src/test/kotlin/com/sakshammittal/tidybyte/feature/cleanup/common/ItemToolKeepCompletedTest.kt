package com.sakshammittal.tidybyte.feature.cleanup.common

import androidx.lifecycle.SavedStateHandle
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sakshammittal.tidybyte.core.media.api.CleanupTool
import com.sakshammittal.tidybyte.core.media.api.MediaItem
import com.sakshammittal.tidybyte.core.media.api.MediaQueries
import com.sakshammittal.tidybyte.fakes.mediaItem
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** keepCompleted: off by default, so every other tool keeps its list and marks. Motion Photos turns it on. */
@RunWith(AndroidJUnit4::class)
class ItemToolKeepCompletedTest {
    private val a = mediaItem(1, "a.jpg", mimeType = "image/jpeg")
    private val b = mediaItem(2, "b.jpg", mimeType = "image/jpeg")
    private val fixture = ToolFixture(listOf(a, b))

    @After
    fun tearDown() = fixture.close()

    /** Leaves keepCompleted at its default. */
    private class DefaultProbe(f: ToolFixture) : ItemToolViewModel(
        SavedStateHandle(), f.media, f.flow, CleanupTool.Screenshots, f.appScope, ItemSort.Largest,
        query = { query(MediaQueries.photos) },
    ) {
        override val visible: StateFlow<List<MediaItem>?> = items

        fun finish(keys: Set<String>) = complete(keys)
    }

    private class KeptProbe(f: ToolFixture) : ItemToolViewModel(
        SavedStateHandle(), f.media, f.flow, CleanupTool.Screenshots, f.appScope, ItemSort.Largest,
        keepCompleted = true,
        query = { query(MediaQueries.photos) },
    ) {
        override val visible: StateFlow<List<MediaItem>?> = items

        fun finish(keys: Set<String>) = complete(keys)
    }

    @Test
    fun byDefaultACompletedKeyChangesNothingAndTheRowLeavesOnTheLibraryChange() {
        val probe = DefaultProbe(fixture)
        idleMain()
        probe.finish(setOf(a.key))
        runBlocking { fixture.media.emitChange(removedKeys = setOf(a.key)) }
        idleMain()
        assertEquals(listOf(b.key), probe.visible.value!!.map { it.key })
        probe.toggle(b)
        assertEquals(setOf(b.key), probe.selection.value.keys)
    }

    @Test
    fun withTheFlagAConvertedRowStaysListedAndCannotBeMarkedAgain() {
        val probe = KeptProbe(fixture)
        idleMain()
        probe.toggle(a)
        probe.finish(setOf(a.key))
        runBlocking { fixture.media.emitChange(removedKeys = setOf(a.key)) }
        idleMain()
        assertEquals(setOf(a.key, b.key), probe.visible.value!!.map { it.key }.toSet())
        assertTrue(probe.selection.value.keys.isEmpty())
        probe.toggle(a)
        probe.selectAll(listOf(a, b))
        assertEquals(setOf(b.key), probe.selection.value.keys)
    }

    @Test
    fun aReloadIsAFreshLoadAndDropsTheConvertedRow() {
        val probe = KeptProbe(fixture)
        idleMain()
        probe.finish(setOf(a.key))
        runBlocking { fixture.media.emitChange(removedKeys = setOf(a.key)) }
        idleMain()
        assertEquals(setOf(a.key, b.key), probe.visible.value!!.map { it.key }.toSet())
        probe.reload()
        idleMain()
        assertEquals(listOf(b.key), probe.visible.value!!.map { it.key })
    }
}
