package com.sakshammittal.tidybyte.fakes

import com.sakshammittal.tidybyte.core.analysis.api.TextAmount
import com.sakshammittal.tidybyte.core.data.api.CleanupKind
import com.sakshammittal.tidybyte.core.media.api.CleanupTool
import com.sakshammittal.tidybyte.core.media.api.MediaAccess
import com.sakshammittal.tidybyte.core.media.api.MediaQueries
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.builtins.serializer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FakesTest {
    @Test
    fun mediaRepositoryQueriesAndEmitsChanges() = runTest {
        val shot = mediaItem(2, displayName = "Screenshot_1.png", relativePath = "Pictures/Screenshots/")
        val repo = FakeMediaRepository(listOf(mediaItem(1), shot, mediaItem(3, relativePath = "Pictures/Trips/")))
        assertEquals(listOf(shot), repo.query(MediaQueries.screenshots))
        assertEquals(listOf(3L, 2L, 1L), repo.query(MediaQueries.all).map { it.id })
        assertEquals(3, repo.albums().size)

        repo.emitChange(removedKeys = setOf(shot.key))
        assertEquals(1, repo.epoch.value)
        assertEquals(setOf(shot.key), repo.changes.first().removedKeys)
        assertEquals(emptyMap<String, Any>(), repo.items(listOf(shot.key)))
    }

    @Test
    fun thumbnailLoaderRecordsCalls() = runTest {
        val loader = FakeThumbnailLoader()
        assertNull(loader.load(mediaItem(1), 256))
        loader.evict(listOf("k"))
        loader.clear()
        assertEquals(listOf("external_primary:1"), loader.loaded)
        assertEquals(listOf("k"), loader.evicted)
        assertEquals(1, loader.clearCalls)
    }

    @Test
    fun mediaMutationsAnswerLikeTheConsentDialog() = runTest {
        val mutations = FakeMediaMutations()
        val items = listOf(mediaItem(1), mediaItem(2))
        mutations.affected = { it - "external_primary:2" }
        val partial = mutations.trash(items)
        assertEquals(setOf("external_primary:2"), partial.failed)

        mutations.declined = true
        val declined = mutations.restore(items)
        assertTrue(declined.declined)
        assertEquals(emptySet<String>(), declined.affected)
        assertEquals(2, mutations.calls.size)
    }

    @Test
    fun accessRepositoryIsSetByTheTest() {
        val access = FakeAccessRepository()
        access.current.value = access.current.value.copy(media = MediaAccess.Partial)
        access.refresh()
        assertEquals(MediaAccess.Partial, access.state.value.media)
        assertEquals(1, access.refreshCalls)
    }

    @Test
    fun analysisEngineAnswersFromItsMaps() = runTest {
        val engine = FakeAnalysisEngine()
        engine.hashes["external_primary:1"] = "abc"
        assertEquals("abc", engine.sha256(mediaItem(1)))
        assertNull(engine.sha256(mediaItem(2)))
        assertNull(engine.motionPhoto(mediaItem(1)))
        assertFalse(TextAmount(0, 0, 0f).isTextHeavy)
        engine.close()
        assertTrue(engine.closed)
    }

    @Test
    fun scanRepositorySavesTheResultAndKeepsACheckpoint() = runTest {
        val scans = FakeScanRepository(backgroundScope)
        val checkpointed = CompletableDeferred<Unit>()
        scans.start(CleanupTool.Blurry, "s1", Int.serializer(), Int.serializer()) {
            checkpoint(5)
            checkpointed.complete(Unit)
            awaitCancellation()
        }
        checkpointed.await()
        scans.cancel(CleanupTool.Blurry)
        scans.start(CleanupTool.Blurry, "s1", Int.serializer(), Int.serializer()) { (resumeFrom ?: 0) + 1 }
        assertEquals(6, scans.result(CleanupTool.Blurry, "s1", Int.serializer()).filterNotNull().first().value)
        assertNull(scans.result(CleanupTool.Blurry, "s2", Int.serializer()).first())
    }

    @Test
    fun scanRepositoryExpiresScanCountsAndReportsErrors() = runTest {
        val scans = FakeScanRepository(backgroundScope)
        scans.start(CleanupTool.Blurry, "s1", Int.serializer(), Int.serializer()) {
            recordCount(3)
            0
        }
        scans.result(CleanupTool.Blurry, "s1", Int.serializer()).filterNotNull().first()
        scans.recordCount(CleanupTool.Screenshots, 9)
        scans.libraryChanged()
        assertEquals(mapOf(CleanupTool.Screenshots to 9), scans.counts.value)

        scans.start(CleanupTool.Similar, "s1", Int.serializer(), Int.serializer()) { error("decoder crashed") }
        assertEquals("decoder crashed", scans.errors.first { it.isNotEmpty() }[CleanupTool.Similar]?.message)
        scans.start(CleanupTool.Similar, "s1", Int.serializer(), Int.serializer()) { 0 }
        assertEquals(emptyMap<CleanupTool, Throwable>(), scans.errors.value)
    }

    @Test
    fun cleanupLedgerNegatesRestores() = runTest {
        val ledger = FakeCleanupLedger()
        ledger.record(CleanupKind.Restored, 2, 10, atMs = 0)
        assertEquals(-10L, ledger.summary.first().lifetimeFreedBytes)
    }

    @Test
    fun assetKeyGuardMatchesOnlyStoredFingerprints() = runTest {
        val guard = FakeAssetKeyGuard()
        val stored = mediaItem(1)
        guard.store(stored)
        val reused = mediaItem(1, sizeBytes = 7)
        assertEquals(setOf(stored.key), guard.verify(listOf(stored)))
        assertEquals(emptySet<String>(), guard.verify(listOf(reused, mediaItem(2))))
    }
}
