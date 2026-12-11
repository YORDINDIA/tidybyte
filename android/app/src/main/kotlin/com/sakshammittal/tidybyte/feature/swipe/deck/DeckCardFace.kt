package com.sakshammittal.tidybyte.feature.swipe.deck

import android.text.format.DateUtils
import androidx.annotation.DrawableRes
import androidx.annotation.OptIn
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.compose.ContentFrame
import androidx.media3.ui.compose.SURFACE_TYPE_TEXTURE_VIEW
import androidx.media3.ui.compose.state.rememberPlayPauseButtonState
import com.sakshammittal.tidybyte.R
import com.sakshammittal.tidybyte.core.designsystem.motion.SwipeMotion
import com.sakshammittal.tidybyte.core.designsystem.theme.LocalTidyColors
import com.sakshammittal.tidybyte.core.designsystem.theme.Spacing
import com.sakshammittal.tidybyte.core.media.api.MediaItem
import com.sakshammittal.tidybyte.core.media.api.ThumbnailLoader
import com.sakshammittal.tidybyte.core.platform.Formatters
import kotlin.math.roundToInt

/** One card: the item plus what only the session knows about it. `MediaItem` has no burst or motion-photo field. */
@Immutable
data class DeckCard(val item: MediaItem, val isBurst: Boolean = false, val isMotionPhoto: Boolean = false)

/**
 * The face of one card (iOS `CardView.swift`): the photo, the badges, the bottom line, the stamps and, on the
 * top card, the video player. The image loads at [cardPx] edge, the top card again at [displayPx]. [shown] holds
 * the key while the bitmap is in composition (the delete gate, SAFE-02); [failed] while its load has failed.
 */
@Composable
internal fun DeckCardFace(
    card: DeckCard,
    isTop: Boolean,
    loader: ThumbnailLoader,
    displayPx: Int,
    shown: MutableSet<String>,
    failed: MutableSet<String>,
    retry: Int,
    onRetry: () -> Unit,
    drag: () -> Offset,
    drawn: () -> Offset,
    zoom: () -> ZoomState,
    player: Player?,
    onPlay: () -> Unit,
    onPlayMotion: (() -> Unit)?,
    reviewReason: String?,
    modifier: Modifier = Modifier,
) {
    val item = card.item
    val key = item.key
    var cardPx by remember { mutableIntStateOf(0) }
    var image by remember(key, item.generationModified) { mutableStateOf<ImageBitmap?>(null) }
    val isFailed = key in failed
    LaunchedEffect(key, item.generationModified, cardPx, isTop, retry) {
        if (cardPx == 0) return@LaunchedEffect
        if (image == null) {
            failed -= key
            val first = loader.load(item, cardPx)
            if (first == null) {
                failed += key
                return@LaunchedEffect
            }
            image = first
        }
        if (isTop && displayPx > cardPx) loader.load(item, displayPx)?.let { image = it }
    }
    DisposableEffect(key) { onDispose { failed -= key } }

    val colors = LocalTidyColors.current
    val scrim = MaterialTheme.colorScheme.scrim
    Box(
        modifier
            .background(MaterialTheme.colorScheme.surfaceContainerHighest)
            .onSizeChanged { cardPx = maxOf(it.width, it.height) },
    ) {
        val bitmap = image
        if (bitmap != null) {
            // The gate opens only while the photo itself is in composition, so a card that comes back by Undo
            // stays delete-locked until it draws again.
            DisposableEffect(key) {
                shown += key
                onDispose { shown -= key }
            }
            Image(
                bitmap,
                contentDescription = null,
                contentScale = ContentScale.Fit,
                modifier = Modifier
                    .fillMaxSize()
                    .background(scrim)
                    .graphicsLayer {
                        val z = zoom()
                        scaleX = z.scale
                        scaleY = z.scale
                        translationX = z.offset.x
                        translationY = z.offset.y
                    },
            )
        } else if (isFailed) {
            LoadFailure(item.isVideo, onRetry, Modifier.align(Alignment.Center))
        }

        if (item.isVideo && isTop && !isFailed) VideoLayer(player, onPlay)

        Box(
            Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .height(140.dp)
                .background(Brush.verticalGradient(listOf(Color.Transparent, scrim.copy(alpha = 0.7f)))),
        )
        Column(Modifier.fillMaxSize()) {
            Badges(card, if (isTop) onPlayMotion else null)
            Spacer(Modifier.weight(1f))
            if (isTop && reviewReason != null) {
                Text(
                    reviewReason,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onFill,
                    modifier = Modifier
                        .padding(horizontal = Spacing.lg)
                        .background(scrim.copy(alpha = 0.7f), RoundedCornerShape(8.dp))
                        .padding(Spacing.sm),
                )
            }
            BottomLine(item)
        }
        Stamps(drag, drawn)
    }
}

@Composable
private fun LoadFailure(isVideo: Boolean, onRetry: () -> Unit, modifier: Modifier) {
    Column(
        modifier.padding(Spacing.xl),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(Spacing.md),
    ) {
        Icon(painterResource(R.drawable.ic_warning), null, Modifier.size(40.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(
            stringResource(if (isVideo) R.string.couldn_t_load_this_video else R.string.couldn_t_load_this_photo),
            style = MaterialTheme.typography.titleMedium,
            textAlign = TextAlign.Center,
        )
        Text(
            stringResource(R.string.you_can_keep_or_skip_it_delete_is_off_until_it_shows),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        FilledTonalButton(onClick = onRetry) { Text(stringResource(R.string.try_loading_again)) }
    }
}

/** One player for the top card (SWIPE-07). A TextureView, so the frame moves and clips with the card. */
@OptIn(UnstableApi::class)
@Composable
private fun VideoLayer(player: Player?, onPlay: () -> Unit) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        if (player != null) {
            // An empty shutter: the still stays visible until the first frame.
            ContentFrame(player, Modifier.fillMaxSize(), surfaceType = SURFACE_TYPE_TEXTURE_VIEW, shutter = {})
            val state = rememberPlayPauseButtonState(player)
            if (state.showPlay) PlayGlyph(state::onClick)
        } else {
            PlayGlyph(onPlay)
        }
    }
}

@Composable
private fun PlayGlyph(onClick: () -> Unit) {
    Icon(
        painterResource(R.drawable.ic_play_circle_fill1),
        contentDescription = stringResource(R.string.play_video_2),
        tint = LocalTidyColors.current.onFill.copy(alpha = 0.9f),
        modifier = Modifier
            .size(56.dp)
            .clickable(role = Role.Button, onClick = onClick),
    )
}

@Composable
private fun Badges(card: DeckCard, onPlayMotion: (() -> Unit)?) {
    Row(
        Modifier.fillMaxWidth().padding(top = Spacing.lg, start = Spacing.lg, end = Spacing.lg),
        horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
    ) {
        // shortcut: the badge plays nothing until AND-34 passes onPlayMotion; without it the badge is hidden.
        if (card.isMotionPhoto && onPlayMotion != null) {
            Badge(R.drawable.ic_motion_photos_on, stringResource(R.string.platform_live_photo), Modifier.clickable(role = Role.Button, onClick = onPlayMotion))
        }
        if (card.isBurst) Badge(R.drawable.ic_burst_mode, stringResource(R.string.burst))
        Spacer(Modifier.weight(1f))
        if (card.item.isFavorite) Badge(R.drawable.ic_favorite_fill1, null)
    }
}

@Composable
private fun Badge(@DrawableRes icon: Int, text: String?, modifier: Modifier = Modifier) {
    val onFill = LocalTidyColors.current.onFill
    Row(
        modifier
            .background(MaterialTheme.colorScheme.scrim.copy(alpha = 0.68f), CircleShape)
            .padding(horizontal = Spacing.sm, vertical = Spacing.xs),
        horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(painterResource(icon), null, Modifier.size(14.dp), tint = onFill)
        if (text != null) Text(text, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold, color = onFill)
    }
}

@Composable
private fun BottomLine(item: MediaItem) {
    val context = LocalContext.current
    val locale = LocalConfiguration.current.locales[0]
    val onFill = LocalTidyColors.current.onFill
    val caption = MaterialTheme.typography.bodySmall
    Row(
        Modifier.fillMaxWidth().padding(start = Spacing.lg, end = Spacing.lg, top = Spacing.sm, bottom = Spacing.lg),
        verticalAlignment = Alignment.Bottom,
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
            if (item.isVideo) {
                Row(horizontalArrangement = Arrangement.spacedBy(Spacing.xs), verticalAlignment = Alignment.CenterVertically) {
                    Icon(painterResource(R.drawable.ic_videocam_fill1), null, Modifier.size(14.dp), tint = onFill)
                    Text(DateUtils.formatElapsedTime(item.durationMs / 1000), style = caption, color = onFill)
                }
            }
            Text(Formatters.mediumDate(item.dateMs, locale), style = caption, color = onFill.copy(alpha = 0.85f))
        }
        Text(
            if (item.sizeBytes > 0) Formatters.fileSize(context, item.sizeBytes) else stringResource(R.string.size_unknown),
            style = caption,
            color = onFill.copy(alpha = 0.85f),
        )
    }
}

internal const val ALBUM_STAMP_TAG = "album_stamp"

/**
 * KEEP and DELETE follow the full drag, mirrored in RTL like the commit (`SwipeCardDeck.swift:98-108`); ALBUM
 * follows an up-drag. The stamps read [drag] in the draw phase, so a drag frame does not recompose the card.
 * [drawn] is the offset the card is drawn at. The ALBUM stamp reads it in the layout phase and moves back by it, so the
 * stamp holds its place while the card rises past the top of the deck.
 */
@Composable
internal fun Stamps(drag: () -> Offset, drawn: () -> Offset) {
    val colors = LocalTidyColors.current
    val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val fullPx = with(LocalDensity.current) { SwipeMotion.STAMP_FULL_DP.dp.toPx() }
    val headline = MaterialTheme.typography.headlineMedium
    // The forward stamp sits on the start side and tilts away from it; the layout mirrors, so the angle does too.
    val angle = if (isRtl) -SwipeMotion.STAMP_ANGLE_DEGREES else SwipeMotion.STAMP_ANGLE_DEGREES
    BoxWithConstraints(
        Modifier
            .fillMaxSize()
            .drawBehind {
                val (delete, keep) = stampOpacities(drag().x, isRtl, fullPx)
                drawRect(colors.deleteFill.copy(alpha = delete * SwipeMotion.STAMP_TINT_MAX))
                drawRect(colors.keepFill.copy(alpha = keep * SwipeMotion.STAMP_TINT_MAX))
            }
            .padding(top = SwipeMotion.STAMP_TOP_PADDING, start = Spacing.xxl, end = Spacing.xxl),
    ) {
        // Wide enough for "KEEP", narrow enough that a long translation shrinks instead of leaving the card.
        val stampMax = maxWidth * 0.6f
        Stamp(
            stringResource(R.string.keep), R.drawable.ic_check, colors.keepFill, headline, stampMax,
            Modifier.align(Alignment.TopStart).graphicsLayer {
                rotationZ = -angle
                alpha = stampOpacities(drag().x, isRtl, fullPx).second
            },
        )
        Stamp(
            stringResource(R.string.delete), R.drawable.ic_delete_fill1, colors.deleteFill, headline, stampMax,
            Modifier.align(Alignment.TopEnd).graphicsLayer {
                rotationZ = angle
                alpha = stampOpacities(drag().x, isRtl, fullPx).first
            },
        )
        Stamp(
            stringResource(R.string.album), R.drawable.ic_create_new_folder, colors.actionFill, MaterialTheme.typography.titleLarge, stampMax,
            Modifier
                .align(Alignment.TopCenter)
                .offset { IntOffset(0, -drawn().y.coerceAtMost(0f).roundToInt()) }
                .graphicsLayer { alpha = albumStampOpacity(drag().y, fullPx) }
                .testTag(ALBUM_STAMP_TAG),
        )
    }
}

@Composable
private fun Stamp(text: String, @DrawableRes icon: Int, color: Color, style: TextStyle, maxWidth: androidx.compose.ui.unit.Dp, modifier: Modifier) {
    Row(
        modifier
            .widthIn(max = maxWidth)
            .border(SwipeMotion.STAMP_STROKE, color, RoundedCornerShape(8.dp))
            .padding(horizontal = Spacing.lg, vertical = Spacing.sm),
        horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(painterResource(icon), null, Modifier.size(with(LocalDensity.current) { style.fontSize.toDp() }), tint = color)
        Text(
            text,
            color = color,
            style = style,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            autoSize = TextAutoSize.StepBased(minFontSize = 12.sp, maxFontSize = style.fontSize),
            modifier = Modifier.weight(1f, fill = false),
        )
    }
}
