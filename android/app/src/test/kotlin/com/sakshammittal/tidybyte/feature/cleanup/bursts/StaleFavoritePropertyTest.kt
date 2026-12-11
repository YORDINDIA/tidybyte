package com.sakshammittal.tidybyte.feature.cleanup.bursts

import androidx.lifecycle.SavedStateHandle
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sakshammittal.tidybyte.core.media.api.AccessState
import com.sakshammittal.tidybyte.core.media.api.MediaAccess
import com.sakshammittal.tidybyte.fakes.FakeAccessRepository
import com.sakshammittal.tidybyte.fakes.FakeMediaRepository
import com.sakshammittal.tidybyte.fakes.forAll
import com.sakshammittal.tidybyte.fakes.nextMediaItems
import com.sakshammittal.tidybyte.feature.cleanup.common.GroupToolState
import com.sakshammittal.tidybyte.feature.cleanup.common.KeeperLadder
import com.sakshammittal.tidybyte.feature.cleanup.common.MediaGroup
import com.sakshammittal.tidybyte.feature.cleanup.common.SavedGroup
import com.sakshammittal.tidybyte.feature.cleanup.common.Selection
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** SAFE-05: a saved result holds the scan's favorite flags; a photo favorited since is never suggested or auto-cleaned. */
@RunWith(AndroidJUnit4::class)
class StaleFavoritePropertyTest {
    @Test
    fun safe05_aFavoriteSinceTheScanIsNeverSuggestedOrAutoCleaned() = forAll(cases = 200) { random, case ->
        val items = random.nextMediaItems(30)
        val groups = mutableListOf<MediaGroup>()
        var rest = items
        while (rest.size >= 2) {
            val group = rest.take(random.nextInt(2, minOf(5, rest.size) + 1))
            rest = rest.drop(group.size)
            groups += MediaGroup("g${groups.size}", group, KeeperLadder.best(group)!!.key)
        }
        val saved = groups.map(SavedGroup::of)
        val later = items.filter { random.nextInt(3) == 0 }.mapTo(HashSet()) { it.key }
        val partial = random.nextBoolean()
        val visible = items.filter { !partial || random.nextInt(4) != 0 }.mapTo(HashSet()) { it.key }
        val media = FakeMediaRepository(items.filter { it.key in visible }.map { if (it.key in later) it.copy(isFavorite = true) else it })
        val access = FakeAccessRepository(AccessState(if (partial) MediaAccess.Partial else MediaAccess.Full, canManageMedia = false, canNotify = false))
        val state = GroupToolState(SavedStateHandle())

        runBlocking {
            state.adopt(1, saved.flatMap { it.items }, media, access) { Selection.suggested(state.live(saved.map { it.group() })) }
        }

        // The favorites the app can know of: today's flag of a photo it can read, the scan's flag of one it cannot.
        val favorites = items.filter { if (it.key in visible) it.isFavorite || it.key in later else it.isFavorite }.mapTo(HashSet()) { it.key }
        val suggested = state.selection.keys intersect favorites
        assertTrue("case $case: suggested favorites $suggested", suggested.isEmpty())
        val cleaned = autoCleanItems(state.live(saved.map { it.group() }), emptySet(), state.selection).map { it.key } intersect favorites
        assertTrue("case $case: auto-cleaned favorites $cleaned", cleaned.isEmpty())
    }
}
