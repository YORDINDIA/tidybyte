package com.sakshammittal.tidybyte.spike

import android.Manifest
import android.app.Activity
import android.content.ContentResolver
import android.content.ContentUris
import android.content.Context
import android.content.IntentSender
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.provider.MediaStore
import android.util.Log
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts.StartIntentSenderForResult
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import org.junit.Assume.assumeTrue
import com.sakshammittal.tidybyte.app.MainActivity
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.regex.Pattern

/** Shared helpers for the Wave 0 spikes. Every observation goes to logcat tag SPIKE before any assert. */
object Spike {
    val instr get() = InstrumentationRegistry.getInstrumentation()
    val ctx: Context get() = instr.targetContext
    val cr: ContentResolver get() = ctx.contentResolver
    val device: UiDevice by lazy { UiDevice.getInstance(instr) }
    val images: Uri = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)
    val videos: Uri = MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)

    /** Host pulls this with `adb pull /sdcard/Android/data/<pkg>/files/spike`. */
    val outDir: File by lazy { File(ctx.getExternalFilesDir(null), "spike").apply { mkdirs() } }

    fun log(msg: String) {
        Log.i("SPIKE", "api${Build.VERSION.SDK_INT} $msg")
    }

    fun shell(cmd: String): String =
        ParcelFileDescriptor.AutoCloseInputStream(instr.uiAutomation.executeShellCommand(cmd))
            .bufferedReader().readText().trim()

    /** Granting does not restart the process; revoking does, so revokes happen on the host. */
    fun grantMediaRead() {
        val perms = if (Build.VERSION.SDK_INT >= 33) {
            listOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO)
        } else {
            listOf(Manifest.permission.READ_EXTERNAL_STORAGE)
        }
        perms.forEach { instr.uiAutomation.grantRuntimePermission(ctx.packageName, it) }
    }

    fun canManageMedia(): Boolean = Build.VERSION.SDK_INT >= 31 && MediaStore.canManageMedia(ctx)
}

data class Row(
    val id: Long,
    val name: String,
    val path: String,
    val trashed: Int,
    val expires: Long,
    val data: String?,
    val owner: String?,
    val uri: Uri,
)

fun query(
    collection: Uri,
    selection: String?,
    args: Array<String>? = null,
    matchTrashed: Int = MediaStore.MATCH_EXCLUDE,
): List<Row> {
    val projection = arrayOf(
        MediaStore.MediaColumns._ID,
        MediaStore.MediaColumns.DISPLAY_NAME,
        MediaStore.MediaColumns.RELATIVE_PATH,
        MediaStore.MediaColumns.IS_TRASHED,
        MediaStore.MediaColumns.DATE_EXPIRES,
        MediaStore.MediaColumns.DATA,
        MediaStore.MediaColumns.OWNER_PACKAGE_NAME,
    )
    val qa = Bundle().apply {
        putString(ContentResolver.QUERY_ARG_SQL_SELECTION, selection)
        putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, args)
        putString(ContentResolver.QUERY_ARG_SQL_SORT_ORDER, MediaStore.MediaColumns.DISPLAY_NAME)
        putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, matchTrashed)
    }
    val out = ArrayList<Row>()
    Spike.cr.query(collection, projection, qa, null)?.use { c ->
        while (c.moveToNext()) {
            val id = c.getLong(0)
            out += Row(
                id, c.getString(1), c.getString(2) ?: "", c.getInt(3),
                if (c.isNull(4)) 0 else c.getLong(4), c.getString(5), c.getString(6),
                ContentUris.withAppendedId(collection, id),
            )
        }
    }
    return out
}

/** One seed.py file; skips the test (instead of failing) on a device that was not seeded. */
fun fixture(collection: Uri, path: String, name: String): Row {
    val row = query(collection, "relative_path=? AND _display_name=?", arrayOf(path, name)).singleOrNull()
    assumeTrue("seed.py fixture missing: $path$name", row != null)
    return row!!
}

fun idsIn(rows: Collection<Row>) = "_id IN (" + rows.joinToString(",") { it.id.toString() } + ")"

enum class Answer { Allow, Deny, Back }

/** Launches consent PendingIntents from MainActivity and answers the MediaProvider dialog with UiAutomator. */
class Consent(private val scenario: ActivityScenario<MainActivity>) {
    data class Outcome(val resultCode: Int, val dialogs: Int, val clicked: String?, val ms: Long) {
        val ok get() = resultCode == Activity.RESULT_OK
    }

    private var seq = 0

    fun run(sender: IntentSender, tag: String, answer: Answer, timeoutMs: Long = 180_000): Outcome {
        val done = CountDownLatch(1)
        val code = AtomicInteger(Int.MIN_VALUE)
        val start = SystemClock.elapsedRealtime()
        scenario.onActivity { a ->
            a.activityResultRegistry.register("spike-${seq++}", StartIntentSenderForResult()) { r ->
                code.set(r.resultCode)
                done.countDown()
            }.launch(IntentSenderRequest.Builder(sender).build())
        }
        var dialogs = 0
        var clicked: String? = null
        val deadline = start + timeoutMs
        var probed = false
        while (done.count > 0 && SystemClock.elapsedRealtime() < deadline) {
            val found = findButton(if (answer == Answer.Allow) ALLOW else DENY, 1_000)
            if (found == null) {
                // No known button after 6 s and no result: keep what is on screen for selector discovery.
                if (!probed && dialogs == 0 && SystemClock.elapsedRealtime() - start > 6_000) {
                    probed = true
                    capture("$tag-nobutton")
                    Spike.log("$tag no known consent button after 6 s; saved $tag-nobutton.xml")
                }
                continue
            }
            dialogs++
            val (label, button) = found
            if (dialogs == 1) capture(tag)
            Spike.log(
                "$tag dialog#$dialogs pkg=${button.applicationPackage} res=${button.resourceName} " +
                    "text='${button.text}' selector=$label",
            )
            if (answer == Answer.Back) {
                Spike.device.pressBack()
                clicked = "pressBack"
                SystemClock.sleep(3_000)
                // On API 36 Back does not dismiss the dialog; record it, then deny so the run can go on.
                Spike.device.findObject(DENY.first().second)?.let {
                    Spike.log("$tag Back ignored: dialog still shown after 3 s; clicking Deny")
                    it.click()
                    clicked = "pressBack(ignored)+res=android:id/button2"
                }
            } else {
                button.click()
                clicked = label
            }
            // Wait for this dialog to go away before looking for another one.
            val gone = SystemClock.elapsedRealtime() + 10_000
            while (Spike.device.findObject(BUTTON_ANY) != null && SystemClock.elapsedRealtime() < gone) {
                SystemClock.sleep(200)
            }
        }
        done.await(maxOf(1, deadline - SystemClock.elapsedRealtime()), TimeUnit.MILLISECONDS)
        val out = Outcome(code.get(), dialogs, clicked, SystemClock.elapsedRealtime() - start)
        Spike.log("$tag outcome resultCode=${out.resultCode} dialogs=${out.dialogs} clicked=${out.clicked} ms=${out.ms}")
        return out
    }

    private fun findButton(selectors: List<Pair<String, BySelector>>, timeoutMs: Long): Pair<String, UiObject2>? {
        val end = SystemClock.elapsedRealtime() + timeoutMs
        do {
            for ((label, sel) in selectors) Spike.device.findObject(sel)?.let { return label to it }
            SystemClock.sleep(150)
        } while (SystemClock.elapsedRealtime() < end)
        return null
    }

    private fun capture(tag: String) {
        Spike.device.takeScreenshot(File(Spike.outDir, "$tag.png"))
        Spike.device.dumpWindowHierarchy(File(Spike.outDir, "$tag.xml"))
    }

    companion object {
        private val MEDIA_PKG: Pattern = Pattern.compile(".*providers\\.media.*")
        val ALLOW = listOf(
            "res=android:id/button1" to By.res("android:id/button1").pkg(MEDIA_PKG),
            "text~allow" to By.text(Pattern.compile("(?i)allow")).pkg(MEDIA_PKG),
        )
        val DENY = listOf(
            "res=android:id/button2" to By.res("android:id/button2").pkg(MEDIA_PKG),
            "text~deny" to By.text(Pattern.compile("(?i)(deny|don.t allow)")).pkg(MEDIA_PKG),
        )
        private val BUTTON_ANY = By.res(Pattern.compile("android:id/button[12]")).pkg(MEDIA_PKG)
    }
}
