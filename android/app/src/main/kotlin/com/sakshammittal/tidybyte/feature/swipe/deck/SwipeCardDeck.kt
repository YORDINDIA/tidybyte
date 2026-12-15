package com.sakshammittal.tidybyte.feature.swipe.deck

import android.content.Context
import androidx.annotation.DrawableRes
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.AnimationVector2D
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableStateSetOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusTarget
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.common.MediaItem as PlayerItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import com.sakshammittal.tidybyte.R
import com.sakshammittal.tidybyte.core.designsystem.component.LocalMediaChangesEnabled
import com.sakshammittal.tidybyte.core.designsystem.motion.SwipeMotion
import com.sakshammittal.tidybyte.core.designsystem.theme.LocalTidyColors
import com.sakshammittal.tidybyte.core.designsystem.theme.Spacing
import com.sakshammittal.tidybyte.core.media.api.MediaItem
import com.sakshammittal.tidybyte.core.media.api.ThumbnailLoader
import com.sakshammittal.tidybyte.core.platform.Formatters
import com.sakshammittal.tidybyte.core.platform.rememberHaptics
import kotlinx.coroutines.launch

/** A card that left the deck and is still animating out. A class, not data, so two flights of one card stay apart. */
private class Flight(val card: DeckCard)

/** Data, so a slot that did not change lets its card skip when the deck recomposes. */
private data class Slot(val card: DeckCard, val depth: Int?)

/**
 * The swipe card deck (AND-15, iOS `SwipeCardDeck.swift`). [cards] is the visible stack, top first; the deck
 * draws at most three. Every decision leaves through [onDecide] or [onUndo]; the caller then advances [cards].
 * An album decision parks the card on top until the caller drops it from [cards], then it flies up.
 *
 * Delete is refused until the top card's bitmap reached composition (SAFE-02): the deck tracks those keys itself.
 * [prefetch] is the next items, loaded at card size so the stack fills without a wait.
 */
@Composable
fun SwipeCardDeck(
    cards: List<DeckCard>,
    canUndo: Boolean,
    onDecide: (MediaItem, DeckAction) -> Unit,
    onUndo: () -> Unit,
    loader: ThumbnailLoader,
    snackbar: SnackbarHostState,
    reduceMotion: Boolean,
    hapticsEnabled: Boolean,
    showZoomHint: Boolean,
    onZoomHintShown: () -> Unit,
    modifier: Modifier = Modifier,
    reviewReason: String? = null,
    prefetch: List<MediaItem> = emptyList(),
    onPlayMotion: ((MediaItem) -> Unit)? = null,
    playerFactory: (Context) -> Player = { ExoPlayer.Builder(it).build() },
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val scope = rememberCoroutineScope()
    val haptics = rememberHaptics(hapticsEnabled)
    val window = LocalWindowInfo.current.containerSize
    val displayPx = maxOf(window.width, window.height)
    val compactHeight = with(density) { window.height.toDp() < 480.dp }
    val canChangeMedia = LocalMediaChangesEnabled.current
    val gateMessage = stringResource(R.string.delete_is_off_until_the_photo_loads)
    val hintMessage = stringResource(R.string.pinch_or_double_tap_a_photo_to_inspect_it)

    val visible = cards.take(3)
    val top = visible.firstOrNull()
    val topKey = top?.item?.key
    val currentCards by rememberUpdatedState(cards)
    val currentReduce by rememberUpdatedState(reduceMotion)
    val currentOnDecide by rememberUpdatedState(onDecide)
    val currentOnUndo by rememberUpdatedState(onUndo)

    val offsets = remember { HashMap<String, Animatable<Offset, AnimationVector2D>>() }
    val alphas = remember { HashMap<String, Animatable<Float, AnimationVector1D>>() }
    fun offsetOf(key: String) = offsets.getOrPut(key) { Animatable(Offset.Zero, Offset.VectorConverter) }
    fun alphaOf(key: String) = alphas.getOrPut(key) { Animatable(1f) }

    val flights = remember { mutableStateListOf<Flight>() }
    val shown = remember { mutableStateSetOf<String>() }
    var parked by remember { mutableStateOf<DeckCard?>(null) }
    val failed = remember { mutableStateSetOf<String>() }
    var deckSize by remember { mutableStateOf(Size.Zero) }
    var cardSize by remember { mutableStateOf(Size.Zero) }
    var zoom by remember(topKey) { mutableStateOf(ZoomState()) }
    // Composition reads only this; the pinch writes zoom on every event, and the card reads it in its draw layer.
    val isZoomed by remember(topKey) { derivedStateOf { zoom.isZoomed } }
    var retry by remember(topKey) { mutableIntStateOf(0) }
    var player by remember { mutableStateOf<Player?>(null) }

    fun releasePlayer() {
        player?.release()
        player = null
    }

    fun startPlayback(item: MediaItem) {
        if (player != null || item.key in failed) return
        player = playerFactory(context).apply {
            setMediaItem(PlayerItem.fromUri(item.uri))
            prepare()
            play()
        }
    }

    fun snapBack(key: String) {
        scope.launch { offsetOf(key).animateTo(Offset.Zero, if (currentReduce) snap() else SwipeMotion.snapBack()) }
    }

    fun fly(card: DeckCard, action: DeckAction, velocity: Offset) {
        val key = card.item.key
        val offset = offsetOf(key)
        val alpha = alphaOf(key)
        val flight = Flight(card)
        flights.removeAll { it.card.item.key == key }
        flights += flight
        scope.launch {
            var landed = false
            try {
                if (currentReduce) {
                    // Reduce Swipe Motion: the card fades out where it is.
                    alpha.animateTo(0f, SwipeMotion.reducedFade())
                } else {
                    val start = offset.value
                    val target = flingTarget(action, start, deckSize.width + deckSize.height, isRtl)
                    offset.animateTo(target, SwipeMotion.fling(), flingVelocity(velocity, start, target))
                }
                landed = true
            } finally {
                // An Undo that lands mid-flight cancels this animation; the card is back in the stack then.
                flights.remove(flight)
                if (landed && currentCards.none { it.item.key == key }) loader.evict(listOf(key))
            }
        }
    }

    /** The one path for every swipe, button, key and TalkBack action (`SwipeCardDeck.swift:475`). */
    fun commit(action: DeckAction, velocity: Offset = Offset.Zero) {
        val card = currentCards.firstOrNull() ?: return
        val key = card.item.key
        parked = null
        if (!canChangeMedia && (action == DeckAction.Album || action == DeckAction.Delete)) {
            snapBack(key)
            return
        }
        if (action == DeckAction.Delete && key !in shown) {
            haptics.blocked()
            snapBack(key)
            if (snackbar.currentSnackbarData?.visuals?.message != gateMessage) scope.launch { snackbar.showSnackbar(gateMessage) }
            return
        }
        releasePlayer()
        if (action == DeckAction.Skip) haptics.tick() else haptics.commit()
        if (action == DeckAction.Album) {
            // Filing is an explicit choice: the card waits on top for the album picker.
            snapBack(key)
            parked = card
            currentOnDecide(card.item, action)
            return
        }
        fly(card, action, velocity)
        currentOnDecide(card.item, action)
    }

    fun undo() {
        haptics.tick()
        currentOnUndo()
    }

    fun toggleZoom() {
        val item = top?.item ?: return
        val from = zoom
        val to = from.toggled(cardSize, contentSize(item, cardSize))
        if (currentReduce) {
            zoom = to
            return
        }
        scope.launch { animate(0f, 1f, animationSpec = SwipeMotion.zoom()) { t, _ -> zoom = ZoomState.lerp(from, to, t) } }
    }

    // The top card changed: a swipe, a skip, an Undo or a decided album card.
    LaunchedEffect(topKey) {
        releasePlayer()
        for (card in visible.drop(1)) {
            val o = offsetOf(card.item.key)
            if (o.value != Offset.Zero) o.snapTo(Offset.Zero)
        }
        val key = topKey ?: return@LaunchedEffect
        alphaOf(key).snapTo(1f)
        val o = offsetOf(key)
        // Undo can land while the card is still flying: bring it home from where it is.
        if (o.isRunning || o.value != Offset.Zero) {
            if (reduceMotion) o.snapTo(Offset.Zero) else o.animateTo(Offset.Zero, SwipeMotion.undoReturn())
        }
    }

    val parkedCard = parked
    val parkedGone = parkedCard != null && cards.none { it.item.key == parkedCard.item.key }
    LaunchedEffect(parkedGone) {
        if (parkedGone) {
            parked = null
            fly(parkedCard, DeckAction.Album, Offset.Zero)
        }
    }

    DisposableEffect(Unit) { onDispose { player?.release() } }

    val topIsPhoto = top != null && !top.item.isVideo
    var hintDone by remember { mutableStateOf(false) }
    LaunchedEffect(showZoomHint && topIsPhoto) {
        if (showZoomHint && topIsPhoto && !hintDone) {
            hintDone = true
            onZoomHintShown()
            // The deck's scope, not this effect's: the hint flag flips at once and would cancel the toast.
            scope.launch { snackbar.showSnackbar(hintMessage) }
        }
    }

    val cardPx = maxOf(cardSize.width, cardSize.height).toInt()
    val prefetchKeys = prefetch.map { it.key }
    // Reserve decoder capacity for the visible photo before warming the next ten.
    val readyForPrefetch = topKey != null && (topKey in shown || topKey in failed)
    LaunchedEffect(prefetchKeys, cardPx, readyForPrefetch) {
        if (readyForPrefetch && cardPx > 0) prefetch.forEach { loader.load(it, cardPx) }
    }

    // Kept tidy so a long session does not hold an Animatable per reviewed card.
    val live = visible.map { it.item.key }.toSet() + flights.map { it.card.item.key } + listOfNotNull(parked?.item?.key)
    offsets.keys.retainAll(live)
    alphas.keys.retainAll(live)

    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    val currentCanUndo by rememberUpdatedState(canUndo)

    Column(
        modifier
            .onPreviewKeyEvent { event ->
                if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                if (event.isCtrlPressed && event.key == Key.Z) {
                    if (currentCanUndo) undo()
                    return@onPreviewKeyEvent true
                }
                val action = arrowAction(event.key, isRtl) ?: return@onPreviewKeyEvent false
                val topCard = currentCards.firstOrNull() ?: return@onPreviewKeyEvent true
                // The key for Delete does nothing while the gate is shut; the dimmed button says why.
                if (action != DeckAction.Delete || topCard.item.key in shown) commit(action)
                true
            }
            .focusRequester(focus)
            .focusTarget(),
    ) {
        val slots = buildList {
            visible.withIndex().reversed().forEach { (depth, card) -> add(Slot(card, depth)) }
            val visibleKeys = visible.map { it.item.key }.toSet()
            parked?.takeIf { it.item.key !in visibleKeys && flights.none { f -> f.card.item.key == it.item.key } }?.let { add(Slot(it, null)) }
            flights.filter { it.card.item.key !in visibleKeys }.forEach { add(Slot(it.card, null)) }
        }
        val stackOffsetPx = with(density) { SwipeMotion.STACK_OFFSET.toPx() }
        val currentTop by rememberUpdatedState(top)
        val currentShown by rememberUpdatedState(shown)

        Box(
            Modifier
                .weight(1f)
                .fillMaxWidth()
                .onSizeChanged { deckSize = Size(it.width.toFloat(), it.height.toFloat()) }
                .pointerInput(topKey, isRtl, canChangeMedia) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        val card = currentTop ?: return@awaitEachGesture
                        val key = card.item.key
                        val offset = offsetOf(key)
                        val start = offset.value
                        val tracker = VelocityTracker()
                        tracker.addPosition(down.uptimeMillis, down.position)
                        var total = Offset.Zero
                        var dragging = false
                        var pinched = false
                        while (true) {
                            val event = awaitPointerEvent()
                            val pressed = event.changes.filter { it.pressed }
                            if (pressed.isEmpty()) break
                            val canZoom = !card.item.isVideo && key in currentShown
                            if (pressed.size > 1 && canZoom && !dragging) {
                                pinched = true
                                val content = contentSize(card.item, cardSize)
                                zoom = zoom.scaledTo(zoom.scale * event.calculateZoom(), cardSize, content)
                                    .pannedBy(event.calculatePan(), cardSize, content)
                                event.changes.forEach { it.consume() }
                                continue
                            }
                            val change = event.changes.firstOrNull { it.id == down.id } ?: pressed.first()
                            val delta = change.positionChange()
                            if (zoom.isZoomed) {
                                // While zoomed a one-finger drag pans the photo; swiping is off.
                                zoom = zoom.pannedBy(delta, cardSize, contentSize(card.item, cardSize))
                                change.consume()
                                continue
                            }
                            if (pinched) continue
                            tracker.addPosition(change.uptimeMillis, change.position)
                            total += delta
                            if (!dragging && total.getDistance() > viewConfiguration.touchSlop) {
                                dragging = true
                                haptics.dragStart()
                                releasePlayer()
                            }
                            if (dragging) {
                                val target = start + total
                                scope.launch { offset.snapTo(target) }
                                change.consume()
                            }
                        }
                        if (pinched) {
                            zoom = zoom.pinchEnded()
                        } else if (dragging) {
                            val v = tracker.calculateVelocity()
                            val velocity = Offset(v.x, v.y)
                            val action = resolveRelease(start + total, velocity, cardSize, density.density, isRtl)
                            if (action == null) snapBack(key) else commit(action, velocity)
                        }
                    }
                }
                .pointerInput(topKey) {
                    detectTapGestures(onDoubleTap = { if (currentTop?.item?.let { !it.isVideo && it.key in currentShown } == true) toggleZoom() })
                },
        ) {
            Box(
                Modifier
                    .align(Alignment.Center)
                    .widthIn(max = 560.dp)
                    .fillMaxSize()
                    .padding(start = Spacing.lg, end = Spacing.lg, top = Spacing.sm, bottom = SwipeMotion.STACK_OFFSET * 2)
                    .onSizeChanged { cardSize = Size(it.width.toFloat(), it.height.toFloat()) },
            ) {
                for (slot in slots) {
                    key(slot.card.item.key) {
                        CardSlot(
                            slot = slot,
                            isTop = slot.depth == 0,
                            offset = offsetOf(slot.card.item.key),
                            alpha = alphaOf(slot.card.item.key),
                            stackOffsetPx = stackOffsetPx,
                            reduceMotion = reduceMotion,
                            loader = loader,
                            displayPx = displayPx,
                            shown = shown,
                            failed = failed,
                            retry = if (slot.depth == 0) retry else 0,
                            onRetry = { retry++ },
                            zoom = if (slot.depth == 0) ({ zoom }) else ({ NO_ZOOM }),
                            isZoomed = slot.depth == 0 && isZoomed,
                            player = if (slot.depth == 0) player else null,
                            onPlay = { startPlayback(slot.card.item) },
                            onPlayMotion = onPlayMotion?.let { play -> { play(slot.card.item) } },
                            reviewReason = reviewReason,
                            canUndo = canUndo,
                            onAction = ::commit,
                            onUndo = ::undo,
                            onToggleZoom = ::toggleZoom,
                        )
                    }
                }
            }
        }
        ActionRow(
            hasCard = top != null,
            deleteEnabled = top != null && top.item.key in shown,
            canUndo = canUndo,
            onAction = { commit(it) },
            onUndo = ::undo,
            compactHeight = compactHeight,
            modifier = Modifier.padding(
                start = Spacing.lg, end = Spacing.lg,
                top = if (compactHeight) Spacing.xs else Spacing.md,
                bottom = if (compactHeight) Spacing.xs else Spacing.sm,
            ),
        )
    }
}

/** The cards under the top one are never zoomed. */
private val NO_ZOOM = ZoomState()

/** The aspect-fit photo size in [frame], with the EXIF rotation applied. */
private fun contentSize(item: MediaItem, frame: Size): Size {
    val turned = item.orientation % 180 != 0
    return ZoomState.fitted(if (turned) item.height else item.width, if (turned) item.width else item.height, frame)
}

@Composable
private fun CardSlot(
    slot: Slot,
    isTop: Boolean,
    offset: Animatable<Offset, AnimationVector2D>,
    alpha: Animatable<Float, AnimationVector1D>,
    stackOffsetPx: Float,
    reduceMotion: Boolean,
    loader: ThumbnailLoader,
    displayPx: Int,
    shown: MutableSet<String>,
    failed: MutableSet<String>,
    retry: Int,
    onRetry: () -> Unit,
    zoom: () -> ZoomState,
    isZoomed: Boolean,
    player: Player?,
    onPlay: () -> Unit,
    onPlayMotion: (() -> Unit)?,
    reviewReason: String?,
    canUndo: Boolean,
    onAction: (DeckAction) -> Unit,
    onUndo: () -> Unit,
    onToggleZoom: () -> Unit,
) {
    val item = slot.card.item
    val density = LocalDensity.current.density
    val depth by animateFloatAsState(
        (slot.depth ?: 0).toFloat(),
        if (reduceMotion) snap() else SwipeMotion.stackReflow(),
        label = "depth",
    )
    val shape = MaterialTheme.shapes.large
    val canChangeMedia = LocalMediaChangesEnabled.current
    val isShown = item.key in shown
    val isFailed = item.key in failed
    // Only the top card speaks; TalkBack users decide through these actions. The cards below build no label.
    val semantics = if (!isTop) Modifier.clearAndSetSemantics { } else {
        val context = LocalContext.current
        val locale = LocalConfiguration.current.locales[0]
        val kind = stringResource(if (item.isVideo) R.string.video else R.string.photo)
        val size = if (item.sizeBytes > 0) Formatters.fileSize(context, item.sizeBytes) else stringResource(R.string.size_unknown)
        val pending = stringResource(R.string.not_loaded_yet_delete_is_off_until_it_shows)
        val label = listOfNotNull(reviewReason, kind, Formatters.mediumDate(item.dateMs, locale), size, pending.takeUnless { isShown }).joinToString(", ")
        val keep = stringResource(R.string.keep_2)
        val delete = stringResource(R.string.delete_2)
        val skip = stringResource(R.string.skip)
        val album = stringResource(R.string.add_to_album)
        val undo = stringResource(R.string.undo)
        val retryLabel = stringResource(R.string.try_loading_again)
        val playVideo = stringResource(R.string.play_video)
        val playMotion = stringResource(R.string.swipe_play_motion)
        val zoomIn = stringResource(R.string.zoom_in)
        val zoomOut = stringResource(R.string.zoom_out)
        Modifier.clearAndSetSemantics {
            contentDescription = label
            customActions = buildList {
                add(CustomAccessibilityAction(keep) { onAction(DeckAction.Keep); true })
                if (canChangeMedia) add(CustomAccessibilityAction(delete) { onAction(DeckAction.Delete); true })
                add(CustomAccessibilityAction(skip) { onAction(DeckAction.Skip); true })
                if (canChangeMedia) add(CustomAccessibilityAction(album) { onAction(DeckAction.Album); true })
                if (canUndo) add(CustomAccessibilityAction(undo) { onUndo(); true })
                if (isFailed) add(CustomAccessibilityAction(retryLabel) { onRetry(); true })
                if (item.isVideo && !isFailed) add(CustomAccessibilityAction(playVideo) { onPlay(); true })
                if (slot.card.isMotionPhoto && onPlayMotion != null) add(CustomAccessibilityAction(playMotion) { onPlayMotion(); true })
                if (!item.isVideo && isShown) {
                    add(CustomAccessibilityAction(if (isZoomed) zoomOut else zoomIn) { onToggleZoom(); true })
                }
            }
        }
    }
    DeckCardFace(
        card = slot.card,
        isTop = isTop,
        loader = loader,
        displayPx = displayPx,
        shown = shown,
        failed = failed,
        retry = retry,
        onRetry = onRetry,
        drag = { offset.value },
        drawn = { drawnOffset(offset.value, reduceMotion) },
        zoom = zoom,
        player = player,
        onPlay = onPlay,
        onPlayMotion = onPlayMotion,
        reviewReason = reviewReason,
        modifier = Modifier
            .fillMaxSize()
            .graphicsLayer {
                val drawn = drawnOffset(offset.value, reduceMotion)
                translationX = drawn.x
                translationY = drawn.y + stackOffset(depth, stackOffsetPx, reduceMotion)
                val scale = stackScale(depth, reduceMotion)
                scaleX = scale
                scaleY = scale
                rotationZ = tiltDegrees(offset.value.x / density, reduceMotion)
                this.alpha = alpha.value
                this.shape = shape
                clip = true
                shadowElevation = 2.dp.toPx()
            }
            .then(semantics),
    )
}

/** Delete, Skip, Undo, Album, Keep from the start edge, so RTL mirrors it with the gestures (`SwipeCardDeck.swift:575-660`). */
@Composable
private fun ActionRow(
    hasCard: Boolean,
    compactHeight: Boolean,
    deleteEnabled: Boolean,
    canUndo: Boolean,
    onAction: (DeckAction) -> Unit,
    onUndo: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalTidyColors.current
    val canChangeMedia = LocalMediaChangesEnabled.current
    // TalkBack names stay on the icons, even when the visible text would crowd out the photo.
    val showLabels = !compactHeight && LocalDensity.current.fontScale < 1.5f
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val big = 60.dp
        val small = 48.dp
        val gap = ((maxWidth - big * 2 - small * 3) / 4).coerceIn(Spacing.xs, Spacing.xxxl)
        Row(
            Modifier.align(Alignment.Center),
            horizontalArrangement = Arrangement.spacedBy(gap),
            verticalAlignment = Alignment.Top,
        ) {
            val labelWidth = small + gap
            DeckButton(R.drawable.ic_delete_fill1, stringResource(R.string.delete_2), stringResource(R.string.swipe_click_delete), colors.deleteFill, big, labelWidth, showLabels, hasCard && canChangeMedia && deleteEnabled) { onAction(DeckAction.Delete) }
            DeckButton(R.drawable.ic_fast_forward, stringResource(R.string.skip), stringResource(R.string.swipe_click_skip), MaterialTheme.colorScheme.surfaceContainerHighest, small, labelWidth, showLabels, hasCard) { onAction(DeckAction.Skip) }
            DeckButton(R.drawable.ic_undo, stringResource(R.string.undo), stringResource(R.string.swipe_click_undo), MaterialTheme.colorScheme.surfaceContainerHighest, small, labelWidth, showLabels, canUndo, onClick = onUndo)
            DeckButton(R.drawable.ic_create_new_folder, stringResource(R.string.album_2), stringResource(R.string.swipe_click_album), colors.actionFill, small, labelWidth, showLabels, hasCard && canChangeMedia, a11yName = stringResource(R.string.add_to_album)) { onAction(DeckAction.Album) }
            DeckButton(R.drawable.ic_check, stringResource(R.string.keep_2), stringResource(R.string.swipe_click_keep), colors.keepFill, big, labelWidth, showLabels, hasCard) { onAction(DeckAction.Keep) }
        }
    }
}

@Composable
private fun DeckButton(
    @DrawableRes icon: Int,
    label: String,
    clickLabel: String,
    fill: Color,
    size: Dp,
    labelWidth: Dp,
    showLabel: Boolean,
    enabled: Boolean,
    a11yName: String = label,
    onClick: () -> Unit,
) {
    Column(
        Modifier
            .alpha(if (enabled) 1f else 0.4f)
            .clickable(enabled = enabled, onClickLabel = clickLabel, role = Role.Button, onClick = onClick),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(Spacing.xs),
    ) {
        // Every circle sits in a 60 dp slot, so the circles share a center line and the labels a baseline.
        Box(Modifier.height(60.dp), contentAlignment = Alignment.Center) {
            Box(Modifier.size(size).clip(CircleShape).background(fill), contentAlignment = Alignment.Center) {
                val secondary = icon == R.drawable.ic_undo || icon == R.drawable.ic_fast_forward
                Icon(
                    painterResource(icon), a11yName, Modifier.size(size * 0.48f),
                    tint = if (secondary) MaterialTheme.colorScheme.onSurface else LocalTidyColors.current.onFill,
                )
            }
        }
        if (showLabel) {
            Text(
                label,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                autoSize = TextAutoSize.StepBased(minFontSize = 8.sp, maxFontSize = MaterialTheme.typography.labelMedium.fontSize),
                // The circle carries the name, so TalkBack does not read it twice.
                modifier = Modifier.widthIn(max = maxOf(labelWidth, size)).clearAndSetSemantics { },
            )
        }
    }
}
