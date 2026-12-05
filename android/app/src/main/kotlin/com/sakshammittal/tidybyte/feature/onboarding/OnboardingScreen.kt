package com.sakshammittal.tidybyte.feature.onboarding

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.sakshammittal.tidybyte.R
import com.sakshammittal.tidybyte.core.data.prefs.PrefKeys
import com.sakshammittal.tidybyte.core.data.prefs.Preferences
import com.sakshammittal.tidybyte.core.designsystem.theme.LocalTidyColors
import com.sakshammittal.tidybyte.core.designsystem.theme.Spacing
import com.sakshammittal.tidybyte.core.media.api.AccessRepository
import com.sakshammittal.tidybyte.core.media.api.MediaAccess
import com.sakshammittal.tidybyte.core.platform.MediaAccessRequest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

private const val PAGES = 3

private data class Page(@StringRes val title: Int, @StringRes val body: Int, @DrawableRes val icon: Int)

private val pages = listOf(
    Page(R.string.swipe_through_your_library, R.string.review_one_photo_at_a_time_swipe_left_to_delete_right_to_kee, R.drawable.ic_gesture),
    Page(R.string.nothing_leaves_your_device, R.string.tidybyte_has_no_account_and_no_servers_every_scan_comparison, R.drawable.ic_shield_lock),
    Page(R.string.access_to_your_photos, R.string.platform_tidybyte_reads_your_library_to_find_duplicates_blurry_shots, R.drawable.ic_photo_library),
)

/**
 * The first run and the Settings "Swipe Guide" (PRD §6.4, `OnboardingView.swift`): three pages, Skip, and on the
 * last page the one system permission request. A partial or denied answer still finishes; the access gate takes it
 * from there. With access already granted (or no [request]), the last button is Done and asks nothing. Finishing or
 * skipping sets `hasCompletedOnboarding`, then calls [onDone]. [gesturePreview] is the first page's demo.
 */
@Composable
fun OnboardingScreen(
    access: AccessRepository,
    request: MediaAccessRequest?,
    preferences: Preferences,
    appScope: CoroutineScope,
    onDone: () -> Unit,
    gesturePreview: @Composable () -> Unit,
    modifier: Modifier = Modifier,
) {
    val media = access.state.collectAsStateWithLifecycle().value.media
    val asks = request != null && media == MediaAccess.None
    var waiting by rememberSaveable { mutableStateOf(false) }
    val finish: () -> Unit = {
        appScope.launch { preferences.set(PrefKeys.hasCompletedOnboarding, true) }
        onDone()
    }
    // Ask first, finish second: the screen stays behind the system dialog, then leaves on any answer.
    LaunchedEffect(waiting, request?.requesting) {
        if (waiting && request?.requesting != true) {
            waiting = false
            finish()
        }
    }
    OnboardingContent(
        asks = asks,
        waiting = waiting,
        onFinish = finish,
        onAllow = {
            waiting = true
            request?.request()
        },
        gesturePreview = gesturePreview,
        modifier = modifier,
    )
}

/** The pages and the buttons. [asks]: the last button requests access. [waiting]: the system dialog is open. */
@Composable
internal fun OnboardingContent(
    asks: Boolean,
    waiting: Boolean,
    onFinish: () -> Unit,
    onAllow: () -> Unit,
    gesturePreview: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    initialPage: Int = 0,
) {
    val pager = rememberPagerState(initialPage) { PAGES }
    val scope = rememberCoroutineScope()
    val last = pager.currentPage == PAGES - 1
    Surface(modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
        Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
            Row(Modifier.fillMaxWidth().padding(horizontal = Spacing.sm, vertical = Spacing.xs), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = onFinish, enabled = !waiting) {
                    Text(stringResource(R.string.skip))
                }
            }
            HorizontalPager(pager, Modifier.weight(1f).fillMaxWidth(), userScrollEnabled = !waiting) { index ->
                PageContent(pages[index], preview = if (index == 0) gesturePreview else null)
            }
            Column(
                Modifier.fillMaxWidth().padding(start = Spacing.xxl, end = Spacing.xxl, bottom = Spacing.xxl, top = Spacing.md),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(Spacing.lg),
            ) {
                PageDots(pager.currentPage)
                val label = when {
                    !last -> R.string.s_continue
                    asks -> R.string.allow_access
                    else -> R.string.done
                }
                Button(
                    onClick = {
                        when {
                            !last -> scope.launch { pager.animateScrollToPage(pager.currentPage + 1) }
                            asks -> onAllow()
                            else -> onFinish()
                        }
                    },
                    enabled = !waiting,
                    modifier = Modifier.widthIn(max = 560.dp).fillMaxWidth().heightIn(min = 48.dp),
                ) {
                    if (waiting) {
                        CircularProgressIndicator(Modifier.size(ButtonDefaults.IconSize), color = LocalContentColor.current, strokeWidth = 2.dp)
                        Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                    }
                    Text(stringResource(label))
                }
            }
        }
    }
}

/** Centered when it fits. The demo takes the height the text leaves; below [MIN_PREVIEW] the page scrolls instead. */
@Composable
private fun PageContent(page: Page, preview: (@Composable () -> Unit)?) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val available = maxHeight - Spacing.lg * 2
        Column(
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .heightIn(min = maxHeight)
                .padding(horizontal = Spacing.xxl, vertical = Spacing.lg),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            PageLayout(available, top = {
                if (preview != null) {
                    preview()
                } else {
                    Icon(painterResource(page.icon), contentDescription = null, tint = LocalTidyColors.current.actionText, modifier = Modifier.size(72.dp))
                }
            }) {
                Column(Modifier.widthIn(max = 560.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(Spacing.md)) {
                    Text(
                        stringResource(page.title),
                        style = MaterialTheme.typography.headlineMedium,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.semantics { heading() },
                    )
                    Text(
                        stringResource(page.body),
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                }
            }
        }
    }
}

/** The smallest height the demo may take. Below it the demo keeps its full size and the page scrolls. */
// shortcut: fixed floor, not the card the page needs; a 360 x 640 phone without system bars fits, one with 2 more body lines falls back. Upgrade: a card floor measured on device.
private val MIN_PREVIEW = 240.dp

/**
 * Stacks [top] over [text]. The text is measured first, so [top] gets the height that is left. Its own max height
 * is that space, or unbounded when the space is under [MIN_PREVIEW].
 */
@Composable
private fun PageLayout(available: Dp, top: @Composable () -> Unit, text: @Composable () -> Unit) {
    Layout(content = { top(); text() }, modifier = Modifier.fillMaxWidth()) { measurables, constraints ->
        val gap = Spacing.xxl.roundToPx()
        val body = measurables[1].measure(Constraints(maxWidth = constraints.maxWidth))
        val room = available.roundToPx() - body.height - gap
        val head = measurables[0].measure(
            Constraints(maxWidth = constraints.maxWidth, maxHeight = if (room >= MIN_PREVIEW.roundToPx()) room else Constraints.Infinity),
        )
        layout(constraints.maxWidth, head.height + gap + body.height) {
            head.placeRelative((constraints.maxWidth - head.width) / 2, 0)
            body.placeRelative((constraints.maxWidth - body.width) / 2, head.height + gap)
        }
    }
}

@Composable
private fun PageDots(current: Int) {
    val label = stringResource(R.string.page_n_of_n, current + 1, PAGES)
    Row(Modifier.clearAndSetSemantics { contentDescription = label }, horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
        repeat(PAGES) { index ->
            val on = index == current
            val width by animateDpAsState(if (on) 20.dp else 8.dp, label = "dot")
            Box(
                Modifier
                    .height(8.dp)
                    .width(width)
                    .background(if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant, CircleShape),
            )
        }
    }
}
