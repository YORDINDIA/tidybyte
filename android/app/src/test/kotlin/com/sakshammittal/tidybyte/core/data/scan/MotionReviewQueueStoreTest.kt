package com.sakshammittal.tidybyte.core.data.scan

import com.sakshammittal.tidybyte.core.media.api.MediaAccess
import com.sakshammittal.tidybyte.core.media.api.MediaRepository
import com.sakshammittal.tidybyte.fakes.FakeMediaRepository
import com.sakshammittal.tidybyte.fakes.mediaItem
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class MotionReviewQueueStoreTest {
    @get:Rule val files = TemporaryFolder()
    private val first = mediaItem(1, "personal-name-never-serialize.jpg")
    private val second = mediaItem(2, "another-local-image.jpg")
    private val media = FakeMediaRepository(listOf(first, second))
    private var version = "media-store-a"
    private var grant = MediaAccess.Full
    private var now = 1_000_000L

    private fun store(repo: MediaRepository = media) =
        MotionReviewQueueStore(SavedScanStore(files.root), repo, { grant }, { version }, { now })

    @Test fun newProcessRestoresOriginalOrderUsingOnlyACompactToken() = runTest {
        val token = requireNotNull(store().start(listOf(second.key, first.key, second.key)))
        assertEquals(36, token.length)
        assertEquals(listOf(second.key, first.key), store().resume(token)?.map { it.key })
        assertFalse(files.root.listFiles()!!.single().readText().contains(first.displayName))
    }

    @Test fun reselectedPartialLibraryRestoresOnlyStillVisibleUnchangedPhotos() = runTest {
        grant = MediaAccess.Partial
        val token = requireNotNull(store().start(listOf(first.key, second.key)))
        media.library = listOf(second)
        assertEquals(listOf(second.key), store().resume(token)?.map { it.key })
        media.library = listOf(second.copy(generationModified = second.generationModified + 1))
        assertTrue(store().resume(token)!!.isEmpty())
    }

    @Test fun refusedAfterPermissionDowngradeOrMediaStoreRecreation() = runTest {
        val token = requireNotNull(store().start(listOf(first.key, second.key)))
        grant = MediaAccess.Partial
        assertNull(store().resume(token))
        grant = MediaAccess.Full
        version = "media-store-recreated"
        assertNull(store().resume(token))
    }

    @Test fun permissionChangedDuringReadNeverPublishesThePreviousScope() = runTest {
        val token = requireNotNull(store().start(listOf(first.key)))
        val switching = object : MediaRepository by media {
            override suspend fun items(keys: Collection<String>) = media.items(keys).also { grant = MediaAccess.None }
        }
        assertNull(store(switching).resume(token))
    }

    @Test fun expiredOrSupersededTokenCannotResolveTheActiveQueue() = runTest {
        val older = requireNotNull(store().start(listOf(first.key)))
        val active = requireNotNull(store().start(listOf(second.key)))
        assertNull(store().resume(older))
        assertNull(store().resume("../../active-motion-review"))
        now += 8L * 24 * 60 * 60 * 1_000
        assertNull(store().resume(active))
        assertTrue(files.root.listFiles()!!.isEmpty())
    }
}
