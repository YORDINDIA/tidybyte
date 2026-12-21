package com.sakshammittal.tidybyte.feature.onboarding

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.sakshammittal.tidybyte.BuildConfig
import com.sakshammittal.tidybyte.R
import com.sakshammittal.tidybyte.core.data.prefs.PrefKeys
import com.sakshammittal.tidybyte.core.data.prefs.Preferences
import com.sakshammittal.tidybyte.core.designsystem.component.PhotoStack
import com.sakshammittal.tidybyte.core.designsystem.component.canvasColor
import com.sakshammittal.tidybyte.core.designsystem.theme.Spacing
import com.sakshammittal.tidybyte.core.media.api.AccessRepository
import com.sakshammittal.tidybyte.core.media.api.MediaAccess
import com.sakshammittal.tidybyte.core.platform.MediaAccessRequest
import com.sakshammittal.tidybyte.core.platform.PermissionAsk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

private const val PAGES = 3

private data class Page(@StringRes val title: Int, @StringRes val body: Int, @DrawableRes val icon: Int)

private val swipePage = Page(
    R.string.swipe_through_your_library,
    R.string.review_one_photo_at_a_time_swipe_left_to_delete_right_to_kee,
    R.drawable.ic_gesture,
)

private val privacyPage = if (BuildConfig.FLAVOR == "google") {
    Page(R.string.all_processing_happens_on_your_device, R.string.settings_privacy_google, R.drawable.ic_shield_lock)
} else {
    Page(R.string.nothing_leaves_your_device, R.string.tidybyte_has_no_account_and_no_servers_every_scan_comparison, R.drawable.ic_shield_lock)
}

private enum class AccessPage(@StringRes val title: Int, @StringRes val body: Int, @StringRes val button: Int = R.string.done) {
    Full(R.string.settings_access_full, R.string.tidybyte_can_review_your_library_on_this_device_nothing_is_u),
    Partial(R.string.limited_photo_access, R.string.tidybyte_can_only_see_the_photos_you_picked_add_more_wheneve),
    Unavailable(R.string.photo_access_is_off, R.string.platform_in_settings_tap_photos_and_choose_full_access),
    Settings(R.string.photo_access_is_off, R.string.platform_ios_is_blocking_tidybyte_from_your_library_and_it_will_not_a, R.string.open_settings),
    Request(R.string.access_to_your_photos, R.string.platform_tidybyte_reads_your_library_to_find_duplicates_blurry_shots, R.string.allow_access),
}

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
    val accessPage = when {
        media == MediaAccess.Full -> AccessPage.Full
        media == MediaAccess.Partial -> AccessPage.Partial
        request == null -> AccessPage.Unavailable
        request.ask == PermissionAsk.DeniedForever -> AccessPage.Settings
        else -> AccessPage.Request
    }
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
        accessPage = accessPage,
        onSettings = { request?.openSettings() },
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

@Composable
private fun OnboardingContent(
    accessPage: AccessPage,
    onSettings: () -> Unit,
    waiting: Boolean,
    onFinish: () -> Unit,
    onAllow: () -> Unit,
    gesturePreview: @Composable () -> Unit,
    modifier: Modifier = Modifier,
) {
    val pager = rememberPagerState { PAGES }
    val scope = rememberCoroutineScope()
    val last = pager.currentPage == PAGES - 1
    Surface(modifier.fillMaxSize(), color = canvasColor) {
        Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
            Row(
                Modifier.fillMaxWidth().padding(start = Spacing.xl, end = Spacing.sm, top = Spacing.xs),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
            ) {
                Box(Modifier.size(36.dp).clip(RoundedCornerShape(11.dp))) {
                    Image(painterResource(R.mipmap.ic_launcher_background), null, Modifier.fillMaxSize().scale(1.32f))
                }
                Text(
                    stringResource(R.string.app_name),
                    Modifier.weight(1f),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                )
                TextButton(onClick = onFinish, enabled = !waiting) {
                    Text(stringResource(R.string.skip))
                }
            }
            HorizontalPager(pager, Modifier.weight(1f).fillMaxWidth(), userScrollEnabled = !waiting) { index ->
                val page = when (index) {
                    0 -> swipePage
                    1 -> privacyPage
                    else -> Page(accessPage.title, accessPage.body, R.drawable.ic_photo_library)
                }
                PageContent(page, preview = if (index == 0) gesturePreview else null)
            }
            Column(
                Modifier.fillMaxWidth().padding(start = Spacing.xxl, end = Spacing.xxl, bottom = Spacing.xxl, top = Spacing.md),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(Spacing.lg),
            ) {
                PageDots(pager.currentPage)
                val label = if (last) accessPage.button else R.string.s_continue
                Button(
                    onClick = {
                        when {
                            !last -> scope.launch { pager.animateScrollToPage(pager.currentPage + 1) }
                            accessPage == AccessPage.Request -> onAllow()
                            accessPage == AccessPage.Settings -> onSettings()
                            else -> onFinish()
                        }
                    },
                    enabled = !waiting && !pager.isScrollInProgress,
                    modifier = Modifier.widthIn(max = 560.dp).fillMaxWidth().heightIn(min = 54.dp),
                ) {
                    if (waiting) {
                        CircularProgressIndicator(Modifier.size(ButtonDefaults.IconSize), color = LocalContentColor.current, strokeWidth = 2.dp)
                        Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                    }
                    Text(stringResource(label), style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
                }
            }
        }
    }
}

/** Centered when it fits. The demo takes the height the text leaves; below the preview minimum the demo keeps that height and the text scrolls. */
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
                    Box(Modifier.size(224.dp), contentAlignment = Alignment.Center) {
                        PhotoStack(width = 192.dp)
                        if (page.icon == R.drawable.ic_shield_lock) {
                            Box(
                                Modifier.align(Alignment.BottomCenter)
                                    .background(MaterialTheme.colorScheme.primary, CircleShape)
                                    .border(5.dp, canvasColor, CircleShape).padding(Spacing.lg),
                            ) {
                                Icon(
                                    painterResource(page.icon), null, Modifier.size(46.dp),
                                    tint = MaterialTheme.colorScheme.onPrimary,
                                )
                            }
                        }
                    }
                }
            }) {
                Column(Modifier.widthIn(max = 560.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(Spacing.md)) {
                    Text(
                        stringResource(page.title),
                        style = MaterialTheme.typography.headlineMedium,
                        fontWeight = FontWeight.Bold,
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

/** Reserve space for the gesture legend at larger font scales. The page scrolls if the text needs more room. */
@Composable
private fun PageLayout(available: Dp, top: @Composable () -> Unit, text: @Composable () -> Unit) {
    Layout(content = { top(); text() }, modifier = Modifier.fillMaxWidth()) { measurables, constraints ->
        val gap = Spacing.xxl.roundToPx()
        val body = measurables[1].measure(Constraints(maxWidth = constraints.maxWidth))
        val room = available.roundToPx() - body.height - gap
        val minimum = 160.dp + 80.dp * (fontScale - 1f).coerceIn(0f, 1f)
        val head = measurables[0].measure(
            Constraints(maxWidth = constraints.maxWidth, maxHeight = maxOf(room, minimum.roundToPx())),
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
            val width by animateDpAsState(if (on) 26.dp else 8.dp, label = "dot")
            Box(
                Modifier
                    .height(8.dp)
                    .width(width)
                    .background(if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant, CircleShape),
            )
        }
    }
}
