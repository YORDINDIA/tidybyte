package com.sakshammittal.tidybyte.widget

import android.content.Context
import android.content.res.Configuration
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import androidx.glance.ExperimentalGlanceApi
import androidx.glance.appwidget.runComposition
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.sakshammittal.tidybyte.R
import com.sakshammittal.tidybyte.core.data.scan.SavedScanStore
import com.sakshammittal.tidybyte.core.work.snapshot.WidgetSnapshot
import com.sakshammittal.tidybyte.core.work.snapshot.WidgetSnapshotStore
import java.io.File
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith

/** Tests the actual Glance-to-RemoteViews translation; real launcher steps are separate. */
@OptIn(ExperimentalGlanceApi::class)
@RunWith(AndroidJUnit4::class)
class StorageWidgetRemoteViewsTest {
    @Test
    fun visibleScreenshotRowUpdatesWithoutRestartingComposition() = runBlocking {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val config = Configuration(app.resources.configuration).apply {
            fontScale = 1f
            setLocale(Locale.US)
        }
        val context = app.createConfigurationContext(config)
        val dir = File(app.cacheDir, "storage-widget-test").apply { deleteRecursively() }
        try {
            val store = WidgetSnapshotStore(SavedScanStore(dir))
            val widget = StorageWidget { store }
            val before = WidgetSnapshot(System.currentTimeMillis(), 50, 100, 2, 30_000, 0, 0, 30_000, 0, 0)
            store.save(before)
            val two = context.resources.getQuantityString(R.plurals.widget_screenshot_count, 2, 2)
            val one = context.resources.getQuantityString(R.plurals.widget_screenshot_count, 1, 1)
            var sawBefore = false
            val after = withTimeout(15_000L) {
                widget.runComposition(context, sizes = listOf(StorageWidget.MEDIUM))
                    .map { remote ->
                        withContext(Dispatchers.Main) {
                            val root = remote.apply(context, FrameLayout(context))
                            texts(root)
                        }
                    }
                    .first { texts ->
                        if (sawBefore) {
                            texts.any { it.contains(one) }
                        } else {
                            if (texts.any { it.contains(two) }) {
                                sawBefore = true
                                store.save(before.copy(screenshotCount = 1, screenshotBytes = 10_000, reclaimableBytes = 10_000))
                            }
                            false
                        }
                    }
            }
            assertFalse(after.any { it.contains(two) })
        } finally {
            dir.deleteRecursively()
        }
    }

    private fun texts(view: View): List<String> = when (view) {
        is TextView -> listOf(view.text.toString())
        is ViewGroup -> (0 until view.childCount).flatMap { texts(view.getChildAt(it)) }
        else -> emptyList()
    }
}
