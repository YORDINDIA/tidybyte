package com.sakshammittal.tidybyte.spike

import android.app.Activity
import android.content.ContentValues
import android.os.Build
import android.provider.MediaStore
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sakshammittal.tidybyte.app.MainActivity
import com.sakshammittal.tidybyte.spike.Spike.cr
import com.sakshammittal.tidybyte.spike.Spike.log
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** SP3: move non-owned media by updating RELATIVE_PATH after one createWriteRequest consent. */
@RunWith(AndroidJUnit4::class)
class Sp3MoveTest {
    @Test
    fun moveImageAndVideo() {
        Spike.grantMediaRead()
        log("SP3 canManageMedia=${Spike.canManageMedia()}")
        assertFalse("SP3 needs MANAGE_MEDIA off", Spike.canManageMedia())
        val img = query(Spike.images, "relative_path=? AND _display_name=?", arrayOf("Pictures/TBSeed/Distinct/", "distinct_city_0.jpg")).single()
        val vid = query(Spike.videos, "relative_path=? AND _display_name=?", arrayOf("Movies/TBSeed/Videos/", "clip_720p_5s.mp4")).single()
        log("SP3 start img id=${img.id} owner=${img.owner} data=${img.data}; vid id=${vid.id} owner=${vid.owner} data=${vid.data}")

        val failures = mutableListOf<String>()
        ActivityScenario.launch(MainActivity::class.java).use { sc ->
            val noGrant = runCatching { move(img, "Pictures/SpikeAlbum/") }
            log("SP3 update without grant -> ${noGrant.exceptionOrNull()?.javaClass?.name ?: "returned ${noGrant.getOrNull()}"}")

            val w = Consent(sc).run(MediaStore.createWriteRequest(cr, listOf(img.uri, vid.uri)).intentSender, "sp3-api${Build.VERSION.SDK_INT}-write", Answer.Allow)
            assertEquals(Activity.RESULT_OK, w.resultCode)

            for (item in listOf(img, vid)) {
                for (target in listOf("Pictures/SpikeAlbum/", "DCIM/SpikeAlbum/", item.path)) {
                    val r = runCatching { move(item, target) }
                    val after = query(if (item === img) Spike.images else Spike.videos, "_id=${item.id}", null).singleOrNull()
                    val onDisk = Spike.shell("ls /sdcard/$target").lines().contains(item.name)
                    val ok = r.getOrNull() == 1 && after?.path == target && onDisk &&
                        after.data == "/storage/emulated/0/$target${item.name}"
                    log(
                        "SP3 move ${item.name} -> $target update=${r.getOrNull()} err=${r.exceptionOrNull()?.let { "${it.javaClass.name}: ${it.message}" }} " +
                            "idSame=${after != null} relPath=${after?.path} data=${after?.data} onDisk=$onDisk ${if (ok) "OK" else "FAIL"}",
                    )
                    if (!ok) failures += "${item.name}->$target"
                }
            }
        }
        log("SP3 failures=$failures")
        assertTrue("moves failed: $failures", failures.isEmpty())
    }

    private fun move(item: Row, target: String): Int =
        cr.update(item.uri, ContentValues().apply { put(MediaStore.MediaColumns.RELATIVE_PATH, target) }, null, null)
}
