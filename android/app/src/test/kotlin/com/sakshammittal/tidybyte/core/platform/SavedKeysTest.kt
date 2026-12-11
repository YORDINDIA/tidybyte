package com.sakshammittal.tidybyte.core.platform

import android.os.Bundle
import android.os.Parcel
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Asset keys packed for saved state: the order, mixed volumes, the size at 25,000 keys and older string lists. */
@RunWith(AndroidJUnit4::class)
class SavedKeysTest {
    private fun roundTrip(bundle: Bundle): Bundle {
        val parcel = Parcel.obtain()
        try {
            parcel.writeBundle(bundle)
            parcel.setDataPosition(0)
            return checkNotNull(parcel.readBundle(javaClass.classLoader))
        } finally {
            parcel.recycle()
        }
    }

    @Test
    fun keysComeBackInOrderAcrossVolumes() {
        val keys = listOf("external_primary:5", "1234-ABCD:9", "1234-ABCD:2", "external_primary:1", "external_primary:7")
        assertEquals(keys, SavedKeys.unpack(roundTrip(SavedKeys.pack(keys))))
    }

    @Test
    fun aSetComesBackWhole() {
        val keys = setOf("external_primary:5", "1234-ABCD:9", "external_primary:1", "1234-ABCD:2")
        assertEquals(keys, SavedKeys.unpack(roundTrip(SavedKeys.pack(keys))).toSet())
    }

    @Test
    fun twentyFiveThousandKeysStayFarUnderTheBinderLimit() {
        val keys = (1L..25_000L).map { "external_primary:${1_000_000 + it}" }
        val parcel = Parcel.obtain()
        try {
            parcel.writeBundle(SavedKeys.pack(keys))
            assertTrue("packed ${parcel.dataSize()} bytes", parcel.dataSize() < 256 * 1024)
        } finally {
            parcel.recycle()
        }
    }

    /** A deck that mixes an SD card with internal storage interleaves volumes key by key: it still packs compactly. */
    @Test
    fun interleavedVolumesStayFarUnderTheBinderLimit() {
        val keys = (1L..25_000L).map { if (it % 2 == 0L) "external_primary:${1_000_000 + it}" else "1234-ABCD:${1_000_000 + it}" }
        val packed = SavedKeys.pack(keys)
        val parcel = Parcel.obtain()
        try {
            parcel.writeBundle(packed)
            assertTrue("packed ${parcel.dataSize()} bytes", parcel.dataSize() < 256 * 1024)
        } finally {
            parcel.recycle()
        }
        assertEquals(keys, SavedKeys.unpack(roundTrip(packed)))
    }

    /** A volume index that points past the volume list reads as no keys. */
    @Test
    fun anOutOfRangeVolumeReadsAsNoKeys() {
        val damaged = SavedKeys.pack(listOf("external_primary:1")).apply { putByteArray("volumeOf", byteArrayOf(3)) }
        assertEquals(emptyList<String>(), SavedKeys.unpack(damaged))
    }

    @Test
    fun anOlderStringListStillReads() {
        assertEquals(listOf("external_primary:1"), SavedKeys.unpack(arrayListOf("external_primary:1")))
        assertEquals(emptyList<String>(), SavedKeys.unpack(null))
    }

    /** A key that does not parse is left out (unmarked), and a damaged bundle reads as no keys, never as other keys. */
    @Test
    fun badInputReadsAsFewerKeys() {
        assertEquals(listOf("external_primary:2"), SavedKeys.unpack(SavedKeys.pack(listOf("nonsense", "v:x", "external_primary:2"))))
        val damaged = SavedKeys.pack(listOf("external_primary:1", "external_primary:2")).apply { putLongArray("ids", longArrayOf(1)) }
        assertEquals(emptyList<String>(), SavedKeys.unpack(damaged))
    }
}
