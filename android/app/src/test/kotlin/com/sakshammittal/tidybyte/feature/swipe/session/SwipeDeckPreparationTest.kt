package com.sakshammittal.tidybyte.feature.swipe.session

import com.sakshammittal.tidybyte.core.media.api.MediaAccess
import com.sakshammittal.tidybyte.core.media.api.MediaItem
import com.sakshammittal.tidybyte.core.media.api.MediaQuery
import com.sakshammittal.tidybyte.core.media.api.MediaRepository
import com.sakshammittal.tidybyte.core.media.api.SwipeFilter
import com.sakshammittal.tidybyte.fakes.FakeAccessRepository
import com.sakshammittal.tidybyte.fakes.FakeMediaRepository
import com.sakshammittal.tidybyte.fakes.mediaItem
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The Home-to-Swipe handoff is one-use and cannot survive a permission or library change. */
class SwipeDeckPreparationTest {
    private val first = mediaItem(1, displayName = "00001_BURST20231015143022123.jpg")
    private val cover = mediaItem(2, displayName = "00002_BURST20231015143022123_COVER.jpg")
    private val single = mediaItem(3)
    private val access = FakeAccessRepository()
    private val media = FakeMediaRepository(listOf(first, cover, single), access.state)
    private var version = "v1"
    private var generation = 9L
    private val preparation = SwipeDeckPreparation(media, access) { mapOf("external_primary" to (version to generation)) }

    @Test
    fun consumesOneQueryAndAppliesCurrentSwipeHistoryToTheWholeBurst() = runTest {
        preparation.start(this)
        val (cards, remaining) = checkNotNull(preparation.take(SwipeFilter.NotSwipedYet, setOf(first.key)))
        assertEquals(listOf(single, cover), cards.map { it.item })
        assertEquals(listOf(single), remaining.map { it.item })
        assertNull(preparation.take(SwipeFilter.AllMedia, emptySet()))
        assertEquals(1, media.queryCalls)
    }

    @Test
    fun partialAccessOrLeavingHomeDoesNotRetainAPreparedLibrary() = runTest {
        access.current.value = access.current.value.copy(media = MediaAccess.Partial)
        preparation.start(this)
        assertNull(preparation.take(SwipeFilter.AllMedia, emptySet()))
        assertEquals(0, media.queryCalls)
        access.current.value = access.current.value.copy(media = MediaAccess.Full)
        preparation.start(this)
        preparation.clear()
        assertNull(preparation.take(SwipeFilter.AllMedia, emptySet()))
    }

    @Test
    fun rechecksEpochPermissionsGenerationAndVolumeIdentityAfterTheRead() = runTest {
        suspend fun reject(change: suspend () -> Unit) {
            val read = CompletableDeferred<Unit>()
            val observed = object : MediaRepository by media {
                override suspend fun queryForReconciliation(query: MediaQuery, requiredKeys: Collection<String>): List<MediaItem> =
                    media.query(query).also { read.complete(Unit) }
            }
            val cache = SwipeDeckPreparation(observed, access) { mapOf("external_primary" to (version to generation)) }
            cache.start(this@runTest)
            read.await()
            change()
            assertNull(cache.take(SwipeFilter.NotSwipedYet, emptySet()))
        }
        reject { generation++ }
        reject { version = "v2" }
        reject { media.emitChange() }
        reject { access.current.value = access.current.value.copy(media = MediaAccess.None) }
    }

    @Test
    fun missingVolumesAndProviderErrorsLeaveTheNormalReadAvailable() = runTest {
        val missing = SwipeDeckPreparation(media, access) { emptyMap() }
        missing.start(this)
        assertNull(missing.take(SwipeFilter.AllMedia, emptySet()))
        val failed = SwipeDeckPreparation(media, access) { throw SecurityException("Access changed") }
        failed.start(this)
        assertNull(failed.take(SwipeFilter.AllMedia, emptySet()))
        assertEquals(0, media.queryCalls)
    }
}
