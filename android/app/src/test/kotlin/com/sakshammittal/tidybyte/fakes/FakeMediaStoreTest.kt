package com.sakshammittal.tidybyte.fakes

import android.content.Context
import android.os.Bundle
import android.provider.MediaStore
import android.provider.MediaStore.MediaColumns
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class FakeMediaStoreTest {
    private val resolver = ApplicationProvider.getApplicationContext<Context>().contentResolver

    private fun ids(volume: String, matchTrashed: Int) = resolver.query(
        MediaStore.Files.getContentUri(volume),
        arrayOf(MediaColumns._ID),
        Bundle().apply { putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, matchTrashed) },
        null,
    )!!.use { c -> buildList { while (c.moveToNext()) add(c.getLong(0)) } }

    @Test
    fun answersByVolumeAndTrashedStateAndRefusesWrites() {
        val store = FakeMediaStore.install()
        store.add(mediaItem(1), mediaItem(2, volume = "1234-abcd"))
        store.insert(store.values(mediaItem(3), trashed = true))
        store.insert(store.values(mediaItem(4), pending = true))

        assertEquals(listOf(1L), ids("external_primary", MediaStore.MATCH_EXCLUDE))
        assertEquals(listOf(1L, 3L), ids("external_primary", MediaStore.MATCH_INCLUDE))
        assertEquals(listOf(3L), ids("external_primary", MediaStore.MATCH_ONLY))
        assertEquals(listOf(2L), ids("1234-abcd", MediaStore.MATCH_EXCLUDE))
        assertEquals(4, store.queries.size)

        store.set(listOf("external_primary:1"), MediaColumns.IS_TRASHED, 1)
        assertEquals(1, store.flag("external_primary:1", MediaColumns.IS_TRASHED))
        store.vanish(listOf("external_primary:1"))
        assertEquals(null, store.flag("external_primary:1", MediaColumns.IS_TRASHED))

        assertThrows(IllegalStateException::class.java) {
            resolver.delete(MediaStore.Files.getContentUri("external_primary"), null, null)
        }
    }
}
