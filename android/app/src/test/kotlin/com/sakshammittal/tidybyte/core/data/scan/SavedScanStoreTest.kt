package com.sakshammittal.tidybyte.core.data.scan

import com.sakshammittal.tidybyte.core.data.api.Saved
import java.io.File
import java.io.IOException
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SavedScanStoreTest {
    @get:Rule val tmp = TemporaryFolder()

    @Serializable
    data class Group(val keys: List<String>, val bytes: Long)

    private val groups = ListSerializer(Group.serializer())
    private val value = listOf(Group(listOf("external_primary:1", "external_primary:2"), 2_000))
    private val dir get() = File(tmp.root, "scans")
    private val store get() = SavedScanStore(dir)

    @Test
    fun missingFileLoadsNull() = runTest {
        assertNull(store.load("duplicates", "s1", groups))
    }

    @Test
    fun roundTrip() = runTest {
        store.save("duplicates", "s1", value, groups, nowMs = 42)
        assertEquals(Saved(value, 42L), store.load("duplicates", "s1", groups))
        assertFalse(File(dir, "duplicates.json.tmp").exists())
    }

    @Test
    fun anotherStampLoadsNull() = runTest {
        store.save("duplicates", "s1", value, groups)
        assertNull(store.load("duplicates", "s2", groups))
    }

    @Test
    fun anOlderFormatOrABrokenFileLoadsNull() = runTest {
        dir.mkdirs()
        val payload = """{"keys":["external_primary:1"],"bytes":1}"""
        File(dir, "old.json").writeText("""{"version":0,"savedAt":1,"stamp":"s1","payload":[$payload]}""")
        File(dir, "current.json").writeText(
            """{"version":${SavedScanStore.FORMAT_VERSION},"savedAt":1,"stamp":"s1","payload":[$payload]}""",
        )
        File(dir, "broken.json").writeText("""{"version":1,"savedAt":""")
        assertNull(store.load("old", "s1", groups))
        assertEquals(1, store.load("current", "s1", groups)?.value?.size)
        assertNull(store.load("broken", "s1", groups))
        assertNull(store.load("current", "s1", Long.serializer()))
    }

    @Test
    fun removeAndClear() = runTest {
        store.save("duplicates", "s1", value, groups)
        store.save("similar", "s1", value, groups)
        store.remove("duplicates")
        assertNull(store.load("duplicates", "s1", groups))
        store.clear()
        assertNull(store.load("similar", "s1", groups))
        assertFalse(dir.exists())
    }

    /** A failed rename throws an IOException, which `flush()` and the scan runner catch. */
    @Test
    fun aFailedRenameThrowsAnIOException() = runTest {
        File(dir, "duplicates.json/child").mkdirs()
        val error = runCatching { store.save("duplicates", "s1", value, groups) }.exceptionOrNull()
        assertTrue(error is IOException)
    }
}
