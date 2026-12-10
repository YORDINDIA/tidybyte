package com.sakshammittal.tidybyte.feature.cleanup.common

import androidx.lifecycle.SavedStateHandle
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sakshammittal.tidybyte.core.media.api.CleanupTool
import com.sakshammittal.tidybyte.core.media.api.MediaAccess
import com.sakshammittal.tidybyte.core.media.api.MediaItem
import com.sakshammittal.tidybyte.core.media.api.MediaQueries
import com.sakshammittal.tidybyte.fakes.mediaItem
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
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
    private class DefaultProbe(f: ToolFixture, excludedKeys: suspend () -> Set<String> = { emptySet() }) : ItemToolViewModel(
        SavedStateHandle(), f.media, f.flow, CleanupTool.Screenshots, f.appScope, ItemSort.Largest,
        query = MediaQueries.photos,
        excludedKeys = excludedKeys,
    ) {
        override val visible: StateFlow<List<MediaItem>?> = items

        fun finish(keys: Set<String>) = complete(keys)
    }

    private class KeptProbe(f: ToolFixture) : ItemToolViewModel(
        SavedStateHandle(), f.media, f.flow, CleanupTool.Screenshots, f.appScope, ItemSort.Largest,
        keepCompleted = true,
        query = MediaQueries.photos,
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

    @Test
    fun onlyChangedKeysAreReadAndAnUnrelatedVideoDoesNotRepublish() {
        val probe = DefaultProbe(fixture)
        idleMain()
        val initial = probe.items.value
        val video = mediaItem(3, "video.mp4", mimeType = "video/mp4")
        fixture.media.library += video
        runBlocking { fixture.media.emitChange(changedKeys = setOf(video.key)) }
        idleMain()
        assertSame(initial, probe.items.value)

        val edit = a.copy(generationModified = a.generationModified + 1)
        fixture.media.library = listOf(edit, b, video)
        runBlocking { fixture.media.emitChange(removedKeys = setOf(b.key), changedKeys = setOf(edit.key)) }
        idleMain()
        assertEquals(listOf(edit), probe.items.value)
        assertEquals(1, fixture.media.queryCalls)
        assertEquals(listOf(setOf(video.key), setOf(edit.key)), fixture.media.itemReads)
    }

    @Test
    fun aReplacementCanHideAndReadmitItsUnchangedOriginal() {
        val copy = mediaItem(3, "copy.jpg", mimeType = "image/jpeg")
        var excluded = emptySet<String>()
        val probe = DefaultProbe(fixture) { excluded }
        idleMain()
        val before = probe.items.value!!.toSet()
        fixture.media.library += copy
        excluded = setOf(a.key, copy.key)
        runBlocking { fixture.media.emitChange(changedKeys = setOf(copy.key)) }
        idleMain()
        assertEquals(listOf(b), probe.items.value)

        excluded = setOf(copy.key)
        runBlocking { fixture.media.emitChange(removedKeys = setOf(copy.key)) }
        idleMain()
        assertEquals(before, probe.items.value!!.toSet())
        assertEquals(1, fixture.media.queryCalls)
        assertEquals(listOf(setOf(a.key)), fixture.media.itemReads)
    }

    @Test
    fun aPermissionDowngradeAndAnIdentityResetForceAuthoritativeReloads() {
        val probe = KeptProbe(fixture)
        idleMain()
        probe.finish(setOf(a.key))
        probe.toggle(b)
        fixture.media.library = listOf(b)
        fixture.access.current.value = fixture.access.current.value.copy(media = MediaAccess.Partial)
        idleMain()
        assertEquals(listOf(b), probe.items.value)

        val reused = b.copy(displayName = "different.jpg", generationModified = b.generationModified + 1)
        probe.toggle(b)
        fixture.media.library = listOf(reused)
        runBlocking { fixture.media.emitChange(versionChanged = true) }
        idleMain()
        assertEquals(listOf(reused), probe.items.value)
        assertTrue(probe.selection.value.keys.isEmpty())
        assertEquals(3, fixture.media.queryCalls)
        assertTrue(fixture.media.itemReads.isEmpty())
    }
}
