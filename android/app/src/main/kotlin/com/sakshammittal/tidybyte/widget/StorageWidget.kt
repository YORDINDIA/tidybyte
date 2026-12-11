package com.sakshammittal.tidybyte.widget

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.text.format.DateUtils
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.GlanceTheme
import androidx.glance.LocalContext
import androidx.glance.LocalSize
import androidx.glance.action.Action
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.LinearProgressIndicator
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.appwidget.appWidgetBackground
import androidx.glance.appwidget.provideContent
import androidx.glance.background
import androidx.glance.layout.Column
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.semantics.contentDescription
import androidx.glance.semantics.semantics
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import com.sakshammittal.tidybyte.R
import com.sakshammittal.tidybyte.app.MainActivity
import com.sakshammittal.tidybyte.app.TidyApplication
import com.sakshammittal.tidybyte.core.platform.Formatters
import com.sakshammittal.tidybyte.core.work.snapshot.WidgetSnapshot
import com.sakshammittal.tidybyte.core.work.snapshot.WidgetSnapshotStore
import java.text.NumberFormat

/** The storage widget (PRD §7, AND-44). It shows the last snapshot only. A tap opens the app at the matching screen. */
class StorageWidget internal constructor(
    private val snapshots: (Context) -> WidgetSnapshotStore,
) : GlanceAppWidget() {
    constructor() : this({ (it.applicationContext as TidyApplication).container.widgetSnapshots })

    override val sizeMode = SizeMode.Responsive(setOf(SMALL, MEDIUM, TALL))

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val store = snapshots(context)
        val initial = store.load()
        provideContent {
            val snapshot by store.updates.collectAsState(initial)
            GlanceTheme {
                val localized = ContextCompat.getContextForLanguage(LocalContext.current)
                StorageContent(localized, snapshot, System.currentTimeMillis())
            }
        }
    }

    companion object {
        val SMALL = DpSize(110.dp, 110.dp)
        val MEDIUM = DpSize(250.dp, 110.dp)
        val TALL = DpSize(250.dp, 220.dp)
    }
}

/** Registered in the manifest. The system finds the widget through `res/xml/storage_widget_info.xml`. */
class StorageWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = StorageWidget()
}

internal data class StorageWidgetLayout(val showDetails: Boolean, val showAge: Boolean, val shortHeadline: Boolean) {
    companion object {
        fun forSize(size: DpSize, fontScale: Float): StorageWidgetLayout {
            val wide = size.width >= StorageWidget.MEDIUM.width
            val tall = size.height >= StorageWidget.TALL.height
            return StorageWidgetLayout(
                showDetails = wide && (tall || fontScale <= 1.2f),
                showAge = tall || (!wide && fontScale <= 1.2f),
                shortHeadline = fontScale > 1.2f,
            )
        }
    }
}

@Composable
private fun StorageContent(context: Context, snapshot: WidgetSnapshot?, now: Long) {
    val layout = StorageWidgetLayout.forSize(LocalSize.current, context.resources.configuration.fontScale)
    val root = GlanceModifier.fillMaxSize().appWidgetBackground()
        .background(GlanceTheme.colors.widgetBackground).padding(8.dp)
    val storage = openLink(context, "tidybyte://storage")
    val title = TextStyle(color = GlanceTheme.colors.onSurface, fontSize = 14.sp, fontWeight = FontWeight.Bold)
    val body = TextStyle(color = GlanceTheme.colors.onSurface, fontSize = 12.sp)
    val muted = TextStyle(color = GlanceTheme.colors.onSurfaceVariant, fontSize = 11.sp)

    if (snapshot == null) {
        Column(modifier = root.clickable(storage)) {
            Text(context.getString(R.string.widget_empty), style = body, maxLines = 3)
        }
        return
    }

    val used = if (snapshot.totalBytes > 0) {
        (snapshot.usedBytes.toDouble() / snapshot.totalBytes).coerceIn(0.0, 1.0)
    } else {
        0.0
    }
    val freeSize = snapshot.reclaimableBytes.takeIf { it > 0 }?.let { Formatters.shortFileSize(context, it) }
    val headline = if (freeSize != null) {
        context.getString(R.string.widget_headline_free, freeSize)
    } else {
        context.getString(R.string.widget_headline_none)
    }
    val percent = NumberFormat.getPercentInstance(context.resources.configuration.locales[0]).format(used)
    val usedLabel = context.getString(R.string.widget_used_percent, percent)
    val age = ageLabel(context, snapshot.capturedAt, now)

    // On an expanded widget, only the summary opens Storage. Quick links are siblings, not nested tap targets.
    Column(modifier = if (layout.showDetails) root else root.clickable(storage)) {
        Column(
            modifier = GlanceModifier.fillMaxWidth().let { modifier ->
                if (layout.showDetails) modifier.clickable(storage) else modifier
            },
        ) {
            Text(
                text = if (layout.shortHeadline && freeSize != null) freeSize else headline,
                modifier = GlanceModifier.semantics { contentDescription = headline },
                style = title,
                maxLines = if (layout.showDetails && (!layout.showAge || layout.shortHeadline)) 1 else 2,
            )
            Text(usedLabel, style = body, maxLines = 1)
            LinearProgressIndicator(
                progress = used.toFloat(),
                modifier = GlanceModifier.fillMaxWidth(),
                color = GlanceTheme.colors.primary,
                backgroundColor = GlanceTheme.colors.surfaceVariant,
            )
            if (layout.showAge && age != null) Text(age, style = muted, maxLines = 1)
        }
        if (layout.showDetails) {
            Spacer(GlanceModifier.height(4.dp))
            WidgetLink(
                widgetRow(context, R.plurals.widget_screenshot_count, snapshot.screenshotCount, snapshot.screenshotBytes),
                openLink(context, "tidybyte://cleanup/screenshots"),
                body,
            )
            WidgetLink(
                widgetRow(context, R.plurals.widget_large_file_count, snapshot.largeFileCount, snapshot.largeFileBytes),
                openLink(context, "tidybyte://cleanup/largeFiles"),
                body,
            )
            if (snapshot.lifetimeFreedBytes > 0) {
                WidgetLink(
                    context.getString(R.string.widget_freed, Formatters.shortFileSize(context, snapshot.lifetimeFreedBytes)),
                    openLink(context, "tidybyte://activity"),
                    muted,
                )
            }
        }
    }
}

private fun widgetRow(context: Context, countResource: Int, count: Int, bytes: Long) = context.getString(
    R.string.widget_row_detail,
    context.resources.getQuantityString(countResource, count, count),
    Formatters.shortFileSize(context, bytes),
)

@Composable
private fun WidgetLink(label: String, action: Action, style: TextStyle) {
    Text(
        text = label,
        modifier = GlanceModifier.fillMaxWidth().clickable(action),
        maxLines = 1,
        style = style,
    )
}

/** Empty before a day has passed, the relative age after a day, and a nudge to open the app after a week. */
private fun ageLabel(context: Context, capturedAt: Long, now: Long): String? {
    val age = now - capturedAt
    return when {
        age < DateUtils.DAY_IN_MILLIS -> null
        age >= 7 * DateUtils.DAY_IN_MILLIS -> context.getString(R.string.widget_open_to_refresh)
        else -> context.getString(
            R.string.widget_updated,
            DateUtils.getRelativeTimeSpanString(capturedAt, now, DateUtils.DAY_IN_MILLIS),
        )
    }
}

/** Opens the app through the deep link. [MainActivity] reads the link with `DeepLink.parse`. */
private fun openLink(context: Context, link: String): Action = actionStartActivity(
    Intent(Intent.ACTION_VIEW, Uri.parse(link)).setClass(context, MainActivity::class.java),
)
