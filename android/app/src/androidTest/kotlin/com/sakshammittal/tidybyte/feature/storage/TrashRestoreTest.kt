package com.sakshammittal.tidybyte.feature.storage

import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sakshammittal.tidybyte.app.TidyApplication
import com.sakshammittal.tidybyte.core.data.api.CleanupKind
import com.sakshammittal.tidybyte.core.data.api.DeletionNotice
import com.sakshammittal.tidybyte.core.media.api.MediaAccess
import com.sakshammittal.tidybyte.core.media.api.MediaQueries
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * AND-50 on a device seeded with `scripts/fixtures/seed.py` (QA lane, not run in the JVM gate). Manual steps: the
 * system dialogs ask for consent to move to the trash and to restore. Accept each one on the device.
 *
 * Trash three photos through the in-app delete, check they list in Recently deleted with about 30 days left, restore
 * two, and check that exactly two come back.
 */
@RunWith(AndroidJUnit4::class)
class TrashRestoreTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val container get() = (context.applicationContext as TidyApplication).container
    private val media get() = container.media

    @Before
    fun fullAccess() {
        assumeTrue("needs full read access", container.access.state.value.media == MediaAccess.Full)
    }

    @Test
    fun threeTrashedPhotosRestoreTwoAndOneStays() = runBlocking {
        val photos = container.media.query(MediaQueries.all).filter { !it.isVideo }.take(3)
        assumeTrue("seed three photos first (scripts/fixtures/seed.py)", photos.size == 3)
        val keys = photos.map { it.key }.toSet()

        container.cleanupDelete.delete(CleanupKind.Screenshots, photos)
        val trashed = media.trashed().filter { it.item.key in keys }
        assertEquals(keys, trashed.map { it.item.key }.toSet())
        val nowSec = System.currentTimeMillis() / 1000
        trashed.forEach { row ->
            val days = (requireNotNull(row.expiresAtSec) - nowSec) / 86_400
            assertTrue("expires in about 30 days, was $days", days in 28..30)
        }

        val chosenKeys = photos.take(2).map { it.key }.toSet()
        val chosen = trashed.map { it.item }.filter { it.key in chosenKeys }
        container.cleanupDelete.restore(DeletionNotice(CleanupKind.Screenshots, chosen, restoreItems = chosen))
        val remaining = media.trashed().map { it.item.key }.filter { it in keys }
        assertEquals(listOf(photos[2].key), remaining)
    }
}
