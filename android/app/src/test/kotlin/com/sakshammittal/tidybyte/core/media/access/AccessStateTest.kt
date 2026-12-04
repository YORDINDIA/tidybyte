package com.sakshammittal.tidybyte.core.media.access

import android.Manifest
import android.app.AppOpsManager
import android.app.Application
import android.os.Build
import android.os.Process
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sakshammittal.tidybyte.core.media.api.MediaAccess
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** PRD §1.4. Each test runs on API 30, 33, 34 and 36. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [30, 33, 34, 36])
class AccessStateTest {
    private val app: Application = ApplicationProvider.getApplicationContext()
    private val sdk = Build.VERSION.SDK_INT

    private fun grant(vararg permissions: String) = shadowOf(app).grantPermissions(*permissions)

    private val fullRead
        get() = if (sdk >= 33) {
            arrayOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO)
        } else {
            arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
        }

    @Test
    fun permissionsPerApiLevelAlwaysIncludeMediaLocation() {
        val expected = when {
            sdk >= 34 -> listOf(
                Manifest.permission.READ_MEDIA_IMAGES,
                Manifest.permission.READ_MEDIA_VIDEO,
                Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED,
                Manifest.permission.ACCESS_MEDIA_LOCATION,
            )
            sdk == 33 -> listOf(
                Manifest.permission.READ_MEDIA_IMAGES,
                Manifest.permission.READ_MEDIA_VIDEO,
                Manifest.permission.ACCESS_MEDIA_LOCATION,
            )
            else -> listOf(Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.ACCESS_MEDIA_LOCATION)
        }
        assertEquals(expected, AndroidAccessRepository(app).mediaPermissions)
    }

    @Test
    fun deniedIsNone() {
        val state = AndroidAccessRepository(app).state.value
        assertEquals(MediaAccess.None, state.media)
        assertEquals(sdk < 33, state.canNotify)
    }

    @Test
    fun grantedReadIsFull() {
        grant(*fullRead)
        assertEquals(MediaAccess.Full, AndroidAccessRepository(app).state.value.media)
    }

    @Test
    fun halfGrantOnApi33PlusIsNotFull() {
        if (sdk < 33) return
        grant(Manifest.permission.READ_MEDIA_IMAGES)
        assertEquals(MediaAccess.None, AndroidAccessRepository(app).state.value.media)
    }

    @Test
    fun userSelectedOnlyIsPartialOnApi34Plus() {
        if (sdk < 33) return
        grant(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
        val expected = if (sdk >= 34) MediaAccess.Partial else MediaAccess.None
        assertEquals(expected, AndroidAccessRepository(app).state.value.media)
    }

    @Test
    fun fullWinsOverUserSelected() {
        if (sdk < 34) return
        grant(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED, *fullRead)
        assertEquals(MediaAccess.Full, AndroidAccessRepository(app).state.value.media)
    }

    @Test
    fun refreshReadsTheNewGrants() {
        val access = AndroidAccessRepository(app)
        grant(*fullRead, Manifest.permission.POST_NOTIFICATIONS)
        assertEquals(MediaAccess.None, access.state.value.media)
        access.refresh()
        assertEquals(MediaAccess.Full, access.state.value.media)
        assertTrue(access.state.value.canNotify)
        shadowOf(app).denyPermissions(*fullRead)
        access.refresh()
        assertEquals(MediaAccess.None, access.state.value.media)
    }

    @Test
    fun manageMediaFollowsTheAppOp() {
        if (sdk < 31) {
            assertFalse(AndroidAccessRepository(app).state.value.canManageMedia)
            return
        }
        // OPSTR_MANAGE_MEDIA is a system API; permissionToOp gives the same name.
        val op = AppOpsManager.permissionToOp(Manifest.permission.MANAGE_MEDIA)!!
        val appOps = shadowOf(app.getSystemService(AppOpsManager::class.java))
        appOps.setMode(op, Process.myUid(), app.packageName, AppOpsManager.MODE_ERRORED)
        val access = AndroidAccessRepository(app)
        assertFalse(access.state.value.canManageMedia)
        appOps.setMode(op, Process.myUid(), app.packageName, AppOpsManager.MODE_ALLOWED)
        access.refresh()
        assertTrue(access.state.value.canManageMedia)
    }
}
