package com.sakshammittal.tidybyte.feature.swipe.deck

import androidx.annotation.DrawableRes
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.InfiniteTransition
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.keyframes
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.sakshammittal.tidybyte.R
import com.sakshammittal.tidybyte.core.designsystem.motion.SwipeMotion
import com.sakshammittal.tidybyte.core.designsystem.theme.LocalTidyColors
import com.sakshammittal.tidybyte.core.designsystem.theme.Spacing

/** Past the full-stamp drag, so each stamp reaches full strength. */
private const val DEMO_DRAG_DP = SwipeMotion.STAMP_FULL_DP + 20f

/** The card moves this share of the demo drag, so it stays inside its frame on a 360 dp screen. */
private const val DEMO_DRAWN = 0.45f

/** One loop: rest, delete, back, album, back, keep, back (ms). */
private const val LOOP_MS = 7200

/**
 * The first-run gesture demo (PRD §6.4): the real card shape and stamps on a demo photo, swiped toward delete, album
 * and keep in a loop. The legend under it always shows the three gestures and lights the one that runs. [reduced]
 * (Reduce Swipe Motion) keeps the card still: the legend alone explains the gestures. It mirrors in RTL.
 */
@Composable
fun SwipeGesturePreview(modifier: Modifier = Modifier, reduced: Boolean = reduceSwipeMotion(null, LocalContext.current)) {
    val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val density = LocalDensity.current
    val travel = with(density) { DEMO_DRAG_DP.dp.toPx() }
    val drag: () -> Offset = if (reduced) {
        { Offset.Zero }
    } else {
        val transition = rememberInfiniteTransition(label = "gesture demo")
        val forward = if (isRtl) -travel else travel
        val x = transition.demoAxis(listOf(0f, -forward, 0f, 0f, 0f, forward, 0f))
        val y = transition.demoAxis(listOf(0f, 0f, 0f, -travel, 0f, 0f, 0f))
        remember(x, y) { { Offset(x.value, y.value) } }
    }
    val active by remember(drag, isRtl, travel) {
        derivedStateOf {
            val d = drag()
            val forward = if (isRtl) -d.x else d.x
            when {
                forward < -travel / 2 -> DeckAction.Delete
                forward > travel / 2 -> DeckAction.Keep
                d.y < -travel / 2 -> DeckAction.Album
                else -> null
            }
        }
    }
    Column(modifier.widthIn(max = 360.dp).fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        Surface(
            shape = MaterialTheme.shapes.large,
            color = MaterialTheme.colorScheme.surfaceContainerHighest,
            shadowElevation = 2.dp,
            modifier = Modifier
                // Room above for the album swipe, so the card never meets the edge of the page.
                .padding(top = (DEMO_DRAG_DP * DEMO_DRAWN).dp)
                .width(168.dp)
                .aspectRatio(3f / 4f)
                .graphicsLayer {
                    val d = drag()
                    translationX = d.x * DEMO_DRAWN
                    translationY = d.y * DEMO_DRAWN
                    rotationZ = tiltDegrees(d.x / density.density, reduced)
                }
                .clearAndSetSemantics {},
        ) {
            Box {
                Image(painterResource(R.drawable.swipe_demo_photo), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                Stamps(drag)
            }
        }
        val tidy = LocalTidyColors.current
        Row(
            Modifier.fillMaxWidth().padding(top = Spacing.xl),
            horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
            verticalAlignment = Alignment.Top,
        ) {
            // The back arrow mirrors in RTL, so each arrow points the way its gesture goes.
            LegendItem(R.drawable.ic_arrow_back, 0f, stringResource(R.string.delete_2), tidy.deleteText, active == DeckAction.Delete)
            LegendItem(R.drawable.ic_arrow_back, if (isRtl) -90f else 90f, stringResource(R.string.add_to_album), tidy.actionText, active == DeckAction.Album)
            LegendItem(R.drawable.ic_arrow_back, 180f, stringResource(R.string.keep_2), tidy.keepText, active == DeckAction.Keep)
        }
    }
}

/** One axis of the loop. [stops] are the values at rest, delete, back, album, back, keep, back. */
@Composable
private fun InfiniteTransition.demoAxis(stops: List<Float>): State<Float> = animateFloat(
    initialValue = 0f,
    targetValue = 0f,
    animationSpec = infiniteRepeatable(
        keyframes {
            durationMillis = LOOP_MS
            // Each move takes 700 ms, then holds; the return is quicker.
            0f at 0 using LinearEasing
            stops[0] at 600 using FastOutSlowInEasing
            stops[1] at 1300 using LinearEasing
            stops[1] at 1900 using FastOutSlowInEasing
            stops[2] at 2400 using LinearEasing
            stops[2] at 2800 using FastOutSlowInEasing
            stops[3] at 3500 using LinearEasing
            stops[3] at 4100 using FastOutSlowInEasing
            stops[4] at 4600 using LinearEasing
            stops[4] at 5000 using FastOutSlowInEasing
            stops[5] at 5700 using LinearEasing
            stops[5] at 6300 using FastOutSlowInEasing
            stops[6] at 6800 using LinearEasing
        },
    ),
    label = "gesture axis",
)

@Composable
private fun androidx.compose.foundation.layout.RowScope.LegendItem(@DrawableRes icon: Int, rotation: Float, label: String, color: Color, active: Boolean) {
    val ink = if (active) color else MaterialTheme.colorScheme.onSurfaceVariant
    Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
        Icon(painterResource(icon), contentDescription = null, tint = ink, modifier = Modifier.rotate(rotation))
        Text(label, style = MaterialTheme.typography.labelLarge, color = ink, textAlign = TextAlign.Center)
    }
}
