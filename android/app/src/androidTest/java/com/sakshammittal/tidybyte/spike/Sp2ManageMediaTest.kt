package com.sakshammittal.tidybyte.spike

import android.Manifest
import android.app.Activity
import android.content.ContentValues
import android.content.pm.PackageManager
import android.provider.MediaStore
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sakshammittal.tidybyte.app.MainActivity
import com.sakshammittal.tidybyte.spike.Spike.cr
import com.sakshammittal.tidybyte.spike.Spike.ctx
import com.sakshammittal.tidybyte.spike.Spike.images
import com.sakshammittal.tidybyte.spike.Spike.log
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * SP2 (API 31+): with MANAGE_MEDIA allowed and only READ_MEDIA_* granted, consent requests skip the dialog.
 * The host grants or revokes ACCESS_MEDIA_LOCATION before each run (a revoke kills the process).
 */
@RunWith(AndroidJUnit4::class)
class Sp2ManageMediaTest {
    @Test
    fun requestsSkipDialog() {
        Spike.grantMediaRead()
        val aml = ctx.checkSelfPermission(Manifest.permission.ACCESS_MEDIA_LOCATION) == PackageManager.PERMISSION_GRANTED
        val res = ctx.checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
        Spike.shell("appops set ${ctx.packageName} MANAGE_MEDIA allow")
        log("SP2 ACCESS_MEDIA_LOCATION=$aml READ_EXTERNAL_STORAGE=$res canManageMedia=${Spike.canManageMedia()}")
        try {
            assertTrue(Spike.canManageMedia())
            val items = query(images, "relative_path=?", arrayOf("Pictures/TBSeed/Bulk/")).takeLast(5)
            val uris = items.map { it.uri }
            val tag = "sp2-aml$aml"
            ActivityScenario.launch(MainActivity::class.java).use { sc ->
                val c = Consent(sc)
                val trash = c.run(MediaStore.createTrashRequest(cr, uris, true).intentSender, "$tag-trash", Answer.Allow, 30_000)
                val trashed = query(images, idsIn(items), null, MediaStore.MATCH_INCLUDE).count { it.trashed == 1 }
                val restore = c.run(MediaStore.createTrashRequest(cr, uris, false).intentSender, "$tag-restore", Answer.Allow, 30_000)
                val restored = query(images, idsIn(items), null, MediaStore.MATCH_INCLUDE).count { it.trashed == 0 }
                val write = c.run(MediaStore.createWriteRequest(cr, uris).intentSender, "$tag-write", Answer.Allow, 30_000)
                val wrote = runCatching {
                    uris.sumOf { cr.update(it, ContentValues().apply { put(MediaStore.MediaColumns.IS_FAVORITE, 1) }, null, null) } +
                        uris.sumOf { cr.update(it, ContentValues().apply { put(MediaStore.MediaColumns.IS_FAVORITE, 0) }, null, null) }
                }
                val fav = c.run(MediaStore.createFavoriteRequest(cr, uris, true).intentSender, "$tag-favorite", Answer.Allow, 30_000)
                val unfav = c.run(MediaStore.createFavoriteRequest(cr, uris, false).intentSender, "$tag-unfavorite", Answer.Allow, 30_000)
                log(
                    "SP2 aml=$aml trash(code=${trash.resultCode},dialogs=${trash.dialogs},trashed=$trashed) " +
                        "restore(code=${restore.resultCode},dialogs=${restore.dialogs},restored=$restored) " +
                        "write(code=${write.resultCode},dialogs=${write.dialogs},updates=${wrote.getOrNull()},err=${wrote.exceptionOrNull()?.javaClass?.simpleName}) " +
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
}
