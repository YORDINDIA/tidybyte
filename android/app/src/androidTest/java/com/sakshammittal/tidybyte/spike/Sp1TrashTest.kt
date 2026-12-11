package com.sakshammittal.tidybyte.spike

import android.app.Activity
import android.os.Build
import android.os.Process
import android.provider.MediaStore
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sakshammittal.tidybyte.app.MainActivity
import com.sakshammittal.tidybyte.spike.Spike.cr
import com.sakshammittal.tidybyte.spike.Spike.images
import com.sakshammittal.tidybyte.spike.Spike.log
import com.sakshammittal.tidybyte.testing.markOnboarded
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.FixMethodOrder
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.MethodSorters

/**
 * SP1: trash requests on items the app does not own (seed.py bulk set, at least 2,001 rows).
 * Run each method in its own `am instrument` call, in order a, b, c: b must start in a fresh process.
 */
@RunWith(AndroidJUnit4::class)
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
class Sp1TrashTest {
    private val bulk = arrayOf("Pictures/TBSeed/Bulk/")
    private val sel = "relative_path=?"

    @Before
    fun setUp() {
        Spike.grantMediaRead()
        log("SP1 pid=${Process.myPid()} canManageMedia=${Spike.canManageMedia()}")
        assertFalse("SP1 needs MANAGE_MEDIA off", Spike.canManageMedia())
    }

    @Test
    fun a_limitCancelTrashRestoreKept() {
        val visible = query(images, sel, bulk)
        val trashedAtStart = query(images, sel, bulk, MediaStore.MATCH_ONLY)
        log("SP1a visible=${visible.size} trashedAtStart=${trashedAtStart.size} owner=${visible.firstOrNull()?.owner}")
        assertEquals("restore leftovers with method c first", 0, trashedAtStart.size)
        assumeTrue("seed at least 2,001 bulk JPEGs", visible.size >= 2001)

        val over = runCatching { MediaStore.createTrashRequest(cr, visible.take(2001).map { it.uri }, true) }
        log("SP1a 2001-item createTrashRequest -> ${over.exceptionOrNull()?.let { "${it.javaClass.name}: ${it.message}" } ?: "no exception"}")

        val chunk = visible.take(2000)
        val uris = chunk.map { it.uri }
        markOnboarded()
        ActivityScenario.launch(MainActivity::class.java).use { sc ->
            val consent = Consent(sc)
            val deny = consent.run(MediaStore.createTrashRequest(cr, uris, true).intentSender, "sp1-api${Build.VERSION.SDK_INT}-deny", Answer.Deny)
            val afterDeny = query(images, sel, bulk, MediaStore.MATCH_ONLY).size
            log("SP1a deny resultCode=${deny.resultCode} trashedAfterDeny=$afterDeny")

            val back = consent.run(MediaStore.createTrashRequest(cr, uris, true).intentSender, "sp1-api${Build.VERSION.SDK_INT}-back", Answer.Back)
            val afterBack = query(images, sel, bulk, MediaStore.MATCH_ONLY).size
            log("SP1a back resultCode=${back.resultCode} trashedAfterBack=$afterBack")

            val allow = consent.run(MediaStore.createTrashRequest(cr, uris, true).intentSender, "sp1-api${Build.VERSION.SDK_INT}-allow", Answer.Allow)
            val nowS = System.currentTimeMillis() / 1000
            val included = query(images, idsIn(chunk), null, MediaStore.MATCH_INCLUDE)
            val trashed = included.filter { it.trashed == 1 }
            val days = trashed.map { (it.expires - nowS) / 86400.0 }
            log(
                "SP1a allow resultCode=${allow.resultCode} dialogs=${allow.dialogs} ms=${allow.ms} trashed=${trashed.size}/2000 " +
                    "expiresDays min=${days.minOrNull()} max=${days.maxOrNull()}",
            )
            trashed.firstOrNull()?.let { log("SP1a trashed sample name=${it.name} data=${it.data} expires=${it.expires} owner=${it.owner}") }
            val onlyNow = query(images, sel, bulk, MediaStore.MATCH_ONLY).size
            val excludedNow = query(images, sel, bulk).size
            log("SP1a same process after consent: MATCH_ONLY=$onlyNow MATCH_EXCLUDE(default)=$excludedNow")

            val kept = chunk.take(10)
            val restore = consent.run(MediaStore.createTrashRequest(cr, kept.map { it.uri }, false).intentSender, "sp1-api${Build.VERSION.SDK_INT}-restore-kept", Answer.Allow)
            val restored = query(images, idsIn(kept), null, MediaStore.MATCH_INCLUDE).count { it.trashed == 0 }
            log("SP1a restore with kept URIs resultCode=${restore.resultCode} dialogs=${restore.dialogs} restored=$restored/10")

            assertEquals(Activity.RESULT_CANCELED, deny.resultCode)
            assertEquals(0, afterDeny)
            assertEquals(Activity.RESULT_CANCELED, back.resultCode)
            assertEquals(0, afterBack)
            assertEquals(Activity.RESULT_OK, allow.resultCode)
            assertEquals(2000, trashed.size)
            assertTrue("DATE_EXPIRES about 30 days", days.all { it in 29.0..31.0 })
            assertEquals(Activity.RESULT_OK, restore.resultCode)
            assertEquals(10, restored)
            if (Build.VERSION.SDK_INT >= 36) assertTrue(over.exceptionOrNull() is IllegalArgumentException)
        }
    }

    @Test
    fun b_trashedVisibleInFreshProcess() {
        val only = query(images, sel, bulk, MediaStore.MATCH_ONLY)
        val include = query(images, sel, bulk, MediaStore.MATCH_INCLUDE)
        val excluded = query(images, sel, bulk)
        log(
            "SP1b fresh process MATCH_ONLY=${only.size} MATCH_INCLUDE=${include.size} (trashed ${include.count { it.trashed == 1 }}) " +
                "MATCH_EXCLUDE=${excluded.size} owner=${only.firstOrNull()?.owner} sampleData=${only.firstOrNull()?.data}",
        )
        assumeTrue("run a_limitCancelTrashRestoreKept first", only.isNotEmpty())
        assertEquals(1990, only.size)
    }

    @Test
    fun c_restoreFromQuery() {
        val only = query(images, sel, bulk, MediaStore.MATCH_ONLY)
        log("SP1c trashed to restore=${only.size}")
        markOnboarded()
        ActivityScenario.launch(MainActivity::class.java).use { sc ->
            val consent = Consent(sc)
            only.chunked(2000).forEachIndexed { i, part ->
                val r = consent.run(MediaStore.createTrashRequest(cr, part.map { it.uri }, false).intentSender, "sp1-api${Build.VERSION.SDK_INT}-restore-query-$i", Answer.Allow)
                log("SP1c chunk $i size=${part.size} resultCode=${r.resultCode} dialogs=${r.dialogs}")
            }
        }
        val left = query(images, sel, bulk, MediaStore.MATCH_ONLY).size
        log("SP1c trashed after restore=$left")
        assertEquals(0, left)
    }
}
