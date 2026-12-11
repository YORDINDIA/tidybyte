package com.sakshammittal.tidybyte.spike

import android.Manifest
import android.app.Activity
import android.content.ContentValues
import android.content.pm.PackageManager
import android.os.Build
import android.provider.MediaStore
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.sakshammittal.tidybyte.app.MainActivity
import com.sakshammittal.tidybyte.spike.Spike.cr
import com.sakshammittal.tidybyte.spike.Spike.ctx
import com.sakshammittal.tidybyte.spike.Spike.images
import com.sakshammittal.tidybyte.spike.Spike.log
import com.sakshammittal.tidybyte.testing.markOnboarded
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * SP2: with MANAGE_MEDIA allowed and only READ_MEDIA_* granted, consent requests skip the dialog.
 * The host grants or revokes ACCESS_MEDIA_LOCATION before each run (a revoke kills the process).
 * Each request type gets its own 5 bulk items that never had a grant; pass `-e sp2Start <n>` to pick a fresh window.
 */
@RunWith(AndroidJUnit4::class)
class Sp2ManageMediaTest {
    private val start = InstrumentationRegistry.getArguments().getString("sp2Start")?.toInt() ?: 4400

    private fun bulk(from: Int, n: Int = 5): List<Row> {
        val names = (from until from + n).map { "bulk_%05d.jpg".format(it) }
        val rows = query(images, "relative_path=? AND _display_name IN (${names.joinToString { "?" }})", arrayOf("Pictures/TBSeed/Bulk/") + names)
        assumeTrue("seed.py bulk set must hold bulk_%05d..%05d".format(from, from + n - 1), rows.size == n)
        return rows
    }

    @Test
    fun requestsSkipDialog() {
        assumeTrue("MANAGE_MEDIA needs API 31", Build.VERSION.SDK_INT >= 31)
        Spike.grantMediaRead()
        val aml = ctx.checkSelfPermission(Manifest.permission.ACCESS_MEDIA_LOCATION) == PackageManager.PERMISSION_GRANTED
        val res = ctx.checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
        Spike.shell("appops set ${ctx.packageName} MANAGE_MEDIA allow")
        log("SP2 start=$start ACCESS_MEDIA_LOCATION=$aml READ_EXTERNAL_STORAGE=$res canManageMedia=${Spike.canManageMedia()}")
        try {
            assertTrue(Spike.canManageMedia())
            val forWrite = bulk(start).map { it.uri }
            val forTrash = bulk(start + 5)
            val forFav = bulk(start + 10).map { it.uri }
            val tag = "sp2-aml$aml"
            markOnboarded()
            ActivityScenario.launch(MainActivity::class.java).use { sc ->
                val c = Consent(sc)
                val write = c.run(MediaStore.createWriteRequest(cr, forWrite).intentSender, "$tag-write", Answer.Allow, 30_000)
                val wrote = runCatching {
                    forWrite.sumOf { cr.update(it, ContentValues().apply { put(MediaStore.MediaColumns.IS_FAVORITE, 1) }, null, null) } +
                        forWrite.sumOf { cr.update(it, ContentValues().apply { put(MediaStore.MediaColumns.IS_FAVORITE, 0) }, null, null) }
                }
                val trash = c.run(MediaStore.createTrashRequest(cr, forTrash.map { it.uri }, true).intentSender, "$tag-trash", Answer.Allow, 30_000)
                val trashed = query(images, idsIn(forTrash), null, MediaStore.MATCH_INCLUDE).count { it.trashed == 1 }
                val restore = c.run(MediaStore.createTrashRequest(cr, forTrash.map { it.uri }, false).intentSender, "$tag-restore", Answer.Allow, 30_000)
                val restored = query(images, idsIn(forTrash), null, MediaStore.MATCH_INCLUDE).count { it.trashed == 0 }
                val fav = c.run(MediaStore.createFavoriteRequest(cr, forFav, true).intentSender, "$tag-favorite", Answer.Allow, 30_000)
                val unfav = c.run(MediaStore.createFavoriteRequest(cr, forFav, false).intentSender, "$tag-unfavorite", Answer.Allow, 30_000)
                log(
                    "SP2 aml=$aml write(code=${write.resultCode},dialogs=${write.dialogs},updates=${wrote.getOrNull()},err=${wrote.exceptionOrNull()?.javaClass?.simpleName}) " +
                        "trash(code=${trash.resultCode},dialogs=${trash.dialogs},trashed=$trashed) restore(code=${restore.resultCode},dialogs=${restore.dialogs},restored=$restored) " +
                        "favorite(code=${fav.resultCode},dialogs=${fav.dialogs}) unfavorite(code=${unfav.resultCode},dialogs=${unfav.dialogs})",
                )
                assertEquals(Activity.RESULT_OK, trash.resultCode)
                assertEquals(0, trash.dialogs)
                assertEquals(5, trashed)
                assertEquals(Activity.RESULT_OK, restore.resultCode)
                assertEquals(0, restore.dialogs)
                assertEquals(5, restored)
                assertEquals(Activity.RESULT_OK, write.resultCode)
                if (aml) assertEquals(0, write.dialogs)
            }
        } finally {
            Spike.shell("appops set ${ctx.packageName} MANAGE_MEDIA default")
            log("SP2 reset appop -> canManageMedia=${Spike.canManageMedia()}")
        }
    }

    /** Control for the favorite result above: the same request with MANAGE_MEDIA off, on items with no earlier grant. */
    @Test
    fun favoriteWithoutManageMedia() {
        Spike.grantMediaRead()
        log("SP2 control start=$start canManageMedia=${Spike.canManageMedia()}")
        assertFalse("run with the MANAGE_MEDIA appop at default", Spike.canManageMedia())
        val items = bulk(start + 15)
        val uris = items.map { it.uri }
        markOnboarded()
        ActivityScenario.launch(MainActivity::class.java).use { sc ->
            val c = Consent(sc)
            val tag = "sp2-api${Build.VERSION.SDK_INT}-nomm"
            val fav = c.run(MediaStore.createFavoriteRequest(cr, uris, true).intentSender, "$tag-favorite", Answer.Allow, 30_000)
            val favs = favoriteCount(items)
            val unfav = c.run(MediaStore.createFavoriteRequest(cr, uris, false).intentSender, "$tag-unfavorite", Answer.Allow, 30_000)
            val left = favoriteCount(items)
            log("SP2 control favorite(code=${fav.resultCode},dialogs=${fav.dialogs},favorites=$favs) unfavorite(code=${unfav.resultCode},dialogs=${unfav.dialogs},favorites=$left)")
            assertEquals(Activity.RESULT_OK, fav.resultCode)
            assertEquals(5, favs)
            assertEquals(Activity.RESULT_OK, unfav.resultCode)
            assertEquals(0, left)
        }
    }

    private fun favoriteCount(items: List<Row>): Int =
        cr.query(images, arrayOf(MediaStore.MediaColumns.IS_FAVORITE), idsIn(items), null, null)?.use { c ->
            var n = 0
            while (c.moveToNext()) n += c.getInt(0)
            n
        } ?: 0
}
