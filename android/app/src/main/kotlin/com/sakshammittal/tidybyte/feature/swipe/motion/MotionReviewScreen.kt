package com.sakshammittal.tidybyte.feature.swipe.motion

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.annotation.OptIn
import androidx.annotation.StringRes
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.AnimationVector2D
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.snap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.MediaItem as Media3MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.compose.ContentFrame
import androidx.media3.ui.compose.SURFACE_TYPE_TEXTURE_VIEW
import com.sakshammittal.tidybyte.R
import com.sakshammittal.tidybyte.app.navigation.SessionGate
import com.sakshammittal.tidybyte.core.designsystem.component.LocalMediaChangesEnabled
import com.sakshammittal.tidybyte.core.designsystem.component.MediaThumbnail
import com.sakshammittal.tidybyte.core.designsystem.component.canvasColor
import com.sakshammittal.tidybyte.core.designsystem.motion.SwipeMotion
import com.sakshammittal.tidybyte.core.designsystem.theme.LocalTidyColors
import com.sakshammittal.tidybyte.core.designsystem.theme.Spacing
import com.sakshammittal.tidybyte.core.media.api.MediaItem
import com.sakshammittal.tidybyte.core.media.api.ThumbnailLoader
import com.sakshammittal.tidybyte.core.platform.Formatters
import com.sakshammittal.tidybyte.core.platform.rememberHaptics
import com.sakshammittal.tidybyte.core.work.compression.CompressionRunner
import com.sakshammittal.tidybyte.feature.swipe.deck.DeckAction
import com.sakshammittal.tidybyte.feature.swipe.deck.drawnOffset
import com.sakshammittal.tidybyte.feature.swipe.deck.flingTarget
import com.sakshammittal.tidybyte.feature.swipe.deck.flingVelocity
import com.sakshammittal.tidybyte.feature.swipe.deck.resolveRelease
import com.sakshammittal.tidybyte.feature.swipe.deck.stackOffset
import com.sakshammittal.tidybyte.feature.swipe.deck.stackScale
import com.sakshammittal.tidybyte.feature.swipe.deck.stampOpacities
import com.sakshammittal.tidybyte.feature.swipe.deck.tiltDegrees
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/**
 * The Motion Photo swipe review (AND-34 part 2, iOS `LivePhotoSwipeReviewView`). The deck is a stack of cards: forward
 * converts, backward keeps the motion. The end grid sets the marks, then Convert Now starts the batch.
 */
@Composable
fun MotionReviewScreen(
    vm: MotionReviewViewModel,
    thumbnails: ThumbnailLoader,
    onExit: () -> Unit,
    reduceMotion: Boolean,
    hapticsEnabled: Boolean,
    gate: SessionGate? = null,
) {
    val deck by vm.state.collectAsStateWithLifecycle()
    val review by vm.review.collectAsStateWithLifecycle()
    val reviewKeys by vm.reviewKeys.collectAsStateWithLifecycle()
    val items by vm.items.collectAsStateWithLifecycle()
    val shown by vm.shownKeys.collectAsStateWithLifecycle()
    val deleteOriginals by vm.deleteOriginals.collectAsStateWithLifecycle()
    val notice by vm.notice.collectAsStateWithLifecycle()
    val startingConversion by vm.startingConversion.collectAsStateWithLifecycle()
    val failedToLoad by vm.failedToLoad.collectAsStateWithLifecycle()
    val expiredQueue by vm.expiredQueue.collectAsStateWithLifecycle()
    val confirmExit by vm.confirmExit.collectAsStateWithLifecycle()
    val playback by vm.currentPlayback.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle, vm) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) vm.closePlayback()
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer); vm.closePlayback() }
    }
    fun clearGate() {
        gate?.let { if (it.active === vm) it.active = null }
    }
    DisposableEffect(gate, vm) {
        gate?.active = vm
        onDispose { clearGate() }
    }
    fun leave() {
        clearGate()
        vm.closePlayback()
        onExit()
    }
    // Cancel is a choice to stay: a parked link must not replay over it later.
    fun cancelExit() {
        vm.cancelExit()
        gate?.clearParked()
    }
    fun requestExit() {
        if (startingConversion) return
        if (vm.needsDeletionDecision) vm.requestDeletionReview() else leave()
    }
    BackHandler { requestExit() }
    val snackbar = remember { SnackbarHostState() }
    val noticeText = notice?.let { stringResource(it.textRes()) }
    LaunchedEffect(notice) {
        val text = noticeText ?: return@LaunchedEffect
        // Show first, then clear: clearing first recomposes with no notice, which cancels this effect and the snackbar.
        snackbar.currentSnackbarData?.dismiss()
        snackbar.showSnackbar(text)
        vm.dismissNotice()
    }
    val haptics = rememberHaptics(hapticsEnabled)
    MotionReviewContent(
        deck = deck,
        review = review,
        reviewKeys = reviewKeys,
        items = items,
        shown = shown,
        deleteOriginals = deleteOriginals,
        thumbnails = thumbnails,
        reduceMotion = reduceMotion,
        snackbar = snackbar,
        onExit = ::requestExit,
        onKeepForLater = ::leave,
        onDecide = { convert ->
            val accepted = vm.decide(convert) != null
            if (accepted) if (convert) haptics.commit() else haptics.tick() else haptics.blocked()
            accepted
        },
        onUndo = { vm.undo() },
        onShown = vm::setShown,
        onOpenReview = vm::openReview,
        onResume = vm::resume,
        onToggle = { vm.toggle(it) },
        onDeleteOriginals = vm::setDeleteOriginals,
        onConvertNow = { vm.convertNow(::leave) },
        onDiscard = { vm.requestDeletionReview() },
        onStartOver = { vm.startOver() },
        startingConversion = startingConversion,
        failedToLoad = failedToLoad,
        onRetry = vm::reload,
        expiredQueue = expiredQueue,
        onPlay = (vm::playMotion).takeIf { vm.canPlayMotion },
    )
    if (confirmExit) {
        val count = deck?.markedIds?.size ?: 0
        AlertDialog(
            onDismissRequest = ::cancelExit,
            title = { Text(pluralStringResource(R.plurals.platform_n_live_photo_to_convert, count, count)) },
            confirmButton = {
                TextButton(onClick = { vm.cancelExit(); leave() }) { Text(stringResource(R.string.keep_for_later)) }
            },
            dismissButton = {
                FlowRow {
                    TextButton(onClick = ::cancelExit) { Text(stringResource(R.string.cancel)) }
                    TextButton(onClick = {
                        scope.launch { if (vm.discardAndConfirm()) leave() }
                    }) { Text(stringResource(R.string.discard)) }
                }
            },
        )
    }
    when (val media = playback) {
        MotionPlayback.Idle -> Unit
        MotionPlayback.Loading -> AlertDialog(
            onDismissRequest = vm::closePlayback,
            text = { Text(stringResource(R.string.loading_video)) },
            confirmButton = { TextButton(onClick = vm::closePlayback) { Text(stringResource(R.string.cancel)) } },
        )
        MotionPlayback.Failed -> AlertDialog(
            onDismissRequest = vm::closePlayback,
            text = { Text(stringResource(R.string.platform_couldn_t_load_the_video_it_may_still_be_in_icloud_please_try)) },
            confirmButton = { TextButton(onClick = vm::closePlayback) { Text(stringResource(R.string.close)) } },
        )
        is MotionPlayback.Playing -> MotionReviewPlayer(media.file, vm::closePlayback)
    }
}

/**
 * The screen without its ViewModel: the deck or the grid, the top bar and the snackbar. [onDecide] returns true when
 * the decision was taken; a refused Convert snaps the card back.
 */
@Composable
internal fun MotionReviewContent(
    deck: MotionReviewDeck?,
    review: Boolean,
    reviewKeys: List<String>,
    items: Map<String, MediaItem>,
    shown: Set<String>,
    deleteOriginals: Boolean,
    thumbnails: ThumbnailLoader,
    reduceMotion: Boolean,
    snackbar: SnackbarHostState,
    onExit: () -> Unit,
    onDecide: (Boolean) -> Boolean,
    onUndo: () -> Unit,
    onShown: (String, Boolean) -> Unit,
    onOpenReview: () -> Unit,
    onResume: () -> Unit,
    onToggle: (String) -> Unit,
    onDeleteOriginals: (Boolean) -> Unit,
    onConvertNow: () -> Unit,
    onDiscard: () -> Unit,
    onStartOver: () -> Unit,
    startingConversion: Boolean = false,
    failedToLoad: Boolean = false,
    onRetry: () -> Unit = {},
    expiredQueue: Boolean = false,
    onPlay: (() -> Unit)? = null,
    onKeepForLater: () -> Unit = onExit,
) {
    Scaffold(
        containerColor = canvasColor,
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(containerColor = canvasColor),
                title = { Text(stringResource(R.string.platform_live_photos), fontWeight = FontWeight.SemiBold) },
                navigationIcon = {
                    IconButton(onClick = onExit) { Icon(painterResource(R.drawable.ic_close), stringResource(R.string.close)) }
                },
                actions = {
                    // Undo and Resume would change the marks that Convert Now is checking.
                    if (deck != null && !startingConversion) {
                        when {
                            !review -> TextButton(onClick = onOpenReview) { Text(stringResource(R.string.done)) }
                            deck.isFinished.not() -> TextButton(onClick = onResume) { Text(stringResource(R.string.resume_session)) }
                            deck.canUndo -> TextButton(onClick = onUndo) { Text(stringResource(R.string.undo)) }
                        }
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        val current = deck ?: run {
            Box(Modifier.padding(padding).fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                    if (failedToLoad) {
                        Text(stringResource(R.string.something_went_wrong), style = MaterialTheme.typography.bodyMedium)
                        TextButton(onClick = onRetry) { Text(stringResource(R.string.try_again)) }
                    } else {
                        CircularProgressIndicator()
                        Text(stringResource(R.string.loading_media), style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
            return@Scaffold
        }
        Box(Modifier.padding(padding).fillMaxSize()) {
            when {
                current.ids.isEmpty() -> EmptyNotice(stringResource(
                    if (expiredQueue) R.string.swipe_deck_gone_body else R.string.cleanup_motion_empty,
                ))
                review -> ReviewGrid(
                    deck = current,
                    keys = reviewKeys,
                    byKey = items,
                    thumbnails = thumbnails,
                    deleteOriginals = deleteOriginals,
                    onToggle = onToggle,
                    onDeleteOriginals = onDeleteOriginals,
                    onConvertNow = onConvertNow,
                    onKeepForLater = onKeepForLater,
                    onDiscard = onDiscard,
                    onStartOver = onStartOver,
                    startingConversion = startingConversion,
                )
                else -> DeckPanel(
                    deck = current,
                    items = items,
                    shown = shown,
                    thumbnails = thumbnails,
                    reduceMotion = reduceMotion,
                    onDecide = onDecide,
                    onUndo = onUndo,
                    onShown = onShown,
                    onPlay = onPlay,
                )
            }
        }
    }
}

/** The notice of a refused or failed start, as text. */
@StringRes
private fun MotionNotice.textRes(): Int = when (this) {
    MotionNotice.PreflightFailed -> R.string.something_went_wrong
    MotionNotice.LibraryChanged -> R.string.removed_changed_or_unavailable_photos_scan_again_to_include
    MotionNotice.ConvertOff -> R.string.swipe_motion_keep_it_convert_off
    is MotionNotice.NotStarted -> when (result) {
        CompressionRunner.Start.NotEnoughSpace -> R.string.there_isn_t_enough_free_space_to_compress_the_selected_photo
        CompressionRunner.Start.NotVisible -> R.string.cleanup_compression_not_visible
        CompressionRunner.Start.DatabaseUnavailable -> R.string.platform_the_on_device_database_for_your_cleanup_history_couldn_t_be
        else -> R.string.cleanup_compression_busy
    }
}

@Composable
private fun EmptyNotice(text: String) {
    Box(Modifier.fillMaxSize().padding(Spacing.xl), contentAlignment = Alignment.Center) {
        Text(text, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/**
 * A card that left the deck and is still flying out, or fading where it is under Reduce Swipe Motion. [offset] is the
 * drag offset, drawn like the top card's. A class, not data, so two flights of one photo stay apart.
 */
private class Flight(
    val item: MediaItem,
    val offset: Animatable<Offset, AnimationVector2D>,
    val alpha: Animatable<Float, AnimationVector1D> = Animatable(1f),
)

/** One card on screen: the top card (depth 0), the card under it (depth 1), or a [flight] (depth null). */
private class MotionSlot(val item: MediaItem, val depth: Int?, val flight: Flight? = null)

@Composable
private fun DeckPanel(
    deck: MotionReviewDeck,
    items: Map<String, MediaItem>,
    shown: Set<String>,
    thumbnails: ThumbnailLoader,
    reduceMotion: Boolean,
    onDecide: (Boolean) -> Boolean,
    onUndo: () -> Unit,
    onShown: (String, Boolean) -> Unit,
    onPlay: (() -> Unit)?,
) {
    val scope = rememberCoroutineScope()
    val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val density = LocalDensity.current
    val touchSlop = LocalViewConfiguration.current.touchSlop
    val context = LocalContext.current
    val topKey = deck.current
    val top = topKey?.let(items::get)
    val next = deck.ids.getOrNull(deck.index + 1)?.let(items::get)
    val drag = remember(topKey) { Animatable(Offset.Zero, Offset.VectorConverter) }
    val flights = remember { mutableStateListOf<Flight>() }
    var cardSize by remember { mutableStateOf(Size.Zero) }
    val stackOffsetPx = with(density) { SwipeMotion.STACK_OFFSET.toPx() }
    val canChangeMedia = LocalMediaChangesEnabled.current
    val canConvert = canChangeMedia && top != null && top.key in shown

    fun snapBack() {
        scope.launch { drag.animateTo(Offset.Zero, if (reduceMotion) snap() else SwipeMotion.snapBack()) }
    }

    fun commit(convert: Boolean, velocity: Offset = Offset.Zero) {
        val item = top ?: return
        val start = drag.value
        if ((convert && !canChangeMedia) || !onDecide(convert)) {
            snapBack()
            return
        }
        val flight = Flight(item, Animatable(start, Offset.VectorConverter))
        flights += flight
        scope.launch {
            if (reduceMotion) {
                // Reduce Swipe Motion: the card fades out where it is, as in the swipe deck.
                flight.alpha.animateTo(0f, SwipeMotion.reducedFade())
            } else {
                val action = if (convert) DeckAction.Keep else DeckAction.Delete
                val target = flingTarget(action, start, cardSize.width + cardSize.height, isRtl)
                flight.offset.animateTo(target, SwipeMotion.fling(), flingVelocity(velocity, start, target))
            }
            flights.remove(flight)
        }
    }

    val label = top?.let {
        listOf(
            stringResource(R.string.platform_live_photo),
            Formatters.mediumDate(it.dateMs, LocalConfiguration.current.locales[0]),
            if (it.sizeBytes > 0) Formatters.fileSize(context, it.sizeBytes) else stringResource(R.string.size_unknown),
        ).joinToString(", ")
    }
    val convertAction = stringResource(R.string.convert)
    val keepAction = stringResource(R.string.keep_2)
    val undoAction = stringResource(R.string.undo)
    val playAction = stringResource(R.string.swipe_play_motion)
    val retryAction = stringResource(R.string.try_loading_again)
    var photoRetry by remember(topKey) { mutableStateOf<(() -> Unit)?>(null) }

    // One keyed loop, as in the swipe deck: the card under the top one stays the same card when it comes up, so its
    // image and its shown state (SAFE-02) carry over, and the decided card flies out with its image.
    val slots = buildList {
        next?.let { add(MotionSlot(it, 1)) }
        top?.let { add(MotionSlot(it, 0)) }
        val onDeck = setOfNotNull(topKey, next?.key)
        flights.toList().asReversed().distinctBy { it.item.key }.asReversed()
            .filter { it.item.key !in onDeck }
            .forEach { add(MotionSlot(it.item, null, it)) }
    }

    Column(Modifier.fillMaxSize().padding(horizontal = Spacing.lg), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            Modifier
                .weight(1f)
                .fillMaxWidth()
                .widthIn(max = 560.dp),
        ) {
            for (slot in slots) {
                key(slot.item.key) {
                    val flight = slot.flight
                    val offset: () -> Offset = when {
                        flight != null -> ({ flight.offset.value })
                        slot.depth == 0 -> ({ drag.value })
                        else -> ({ Offset.Zero })
                    }
                    val isTop = slot.depth == 0
                    val stackDepth = (slot.depth ?: 0).toFloat()
                    MotionCard(
                        item = slot.item,
                        drag = offset,
                        isRtl = isRtl,
                        isTop = isTop,
                        thumbnails = thumbnails,
                        onShown = onShown,
                        onRetryAvailable = { photoRetry = it },
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(bottom = SwipeMotion.STACK_OFFSET * 2)
                            .then(if (isTop) Modifier.onSizeChanged { cardSize = Size(it.width.toFloat(), it.height.toFloat()) } else Modifier)
                            .graphicsLayer {
                                // The thresholds and the stamps read the full drag; the card draws a quarter of it under
                                // Reduce Swipe Motion, with no tilt and a still stack (PRD §2.3).
                                val d = offset()
                                val drawn = drawnOffset(d, reduceMotion)
                                translationX = drawn.x
                                translationY = drawn.y + stackOffset(stackDepth, stackOffsetPx, reduceMotion)
                                val scale = stackScale(stackDepth, reduceMotion)
                                scaleX = scale
                                scaleY = scale
                                rotationZ = tiltDegrees(d.x / density.density, reduceMotion)
                                alpha = flight?.alpha?.value ?: 1f
                            }
                            .then(if (!isTop) Modifier else Modifier
                                .clearAndSetSemantics {
                                    contentDescription = label.orEmpty()
                                    customActions = listOfNotNull(
                                        if (canChangeMedia) CustomAccessibilityAction(convertAction) { commit(true); true } else null,
                                        CustomAccessibilityAction(keepAction) { commit(false); true },
                                        if (deck.canUndo) CustomAccessibilityAction(undoAction) { onUndo(); true } else null,
                                        onPlay?.let { play -> CustomAccessibilityAction(playAction) { play(); true } },
                                        photoRetry?.let { retry -> CustomAccessibilityAction(retryAction) { retry(); true } },
                                    )
                                }
                                .pointerInput(topKey, isRtl, reduceMotion, canChangeMedia) {
                                    awaitEachGesture {
                                        val down = awaitFirstDown(requireUnconsumed = false)
                                        val origin = drag.value
                                        val tracker = VelocityTracker()
                                        tracker.addPosition(down.uptimeMillis, down.position)
                                        var total = Offset.Zero
                                        var dragging = false
                                        while (true) {
                                            val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                                            if (!change.pressed) break
                                            total += change.positionChange()
                                            tracker.addPosition(change.uptimeMillis, change.position)
                                            if (!dragging && total.getDistance() > touchSlop) dragging = true
                                            if (dragging) {
                                                change.consume()
                                                scope.launch { drag.snapTo(origin + total) }
                                            }
                                        }
                                        if (!dragging) return@awaitEachGesture
                                        val v = tracker.calculateVelocity()
                                        val velocity = Offset(v.x, v.y)
                                        val release = resolveRelease(origin + total, velocity, cardSize, density.density, isRtl)
                                        when (motionDecision(release)) {
                                            true -> commit(true, velocity)
                                            false -> commit(false, velocity)
                                            null -> snapBack()
                                        }
                                    }
                                }),
                    )
                }
            }
            if (top != null && onPlay != null) {
                Button(onClick = onPlay, modifier = Modifier.align(Alignment.TopEnd).fillMaxWidth(0.49f).padding(Spacing.sm)) {
                    Text(playAction)
                }
            }
            photoRetry?.takeIf { top != null }?.let { retry ->
                Button(onClick = retry, modifier = Modifier.align(Alignment.Center)) { Text(retryAction) }
            }
        }
        ReviewButtons(
            canConvert = canConvert,
            hasCard = top != null,
            canUndo = deck.canUndo,
            onKeep = { commit(false) },
            onUndo = onUndo,
            onConvert = { commit(true) },
            modifier = Modifier.padding(top = Spacing.md, bottom = Spacing.sm),
        )
    }
}

/**
 * One photo: the image, the badge and the caption, and the Convert and Keep stamps. The image shows once it is in
 * composition, and that opens the Convert gate (SAFE-02) through [onShown]. Only the top card offers its retry.
 */
@Composable
private fun MotionCard(
    item: MediaItem,
    drag: () -> Offset,
    isRtl: Boolean,
    isTop: Boolean,
    thumbnails: ThumbnailLoader,
    onShown: (String, Boolean) -> Unit,
    onRetryAvailable: ((() -> Unit)?) -> Unit,
    modifier: Modifier,
) {
    val key = item.key
    val colors = LocalTidyColors.current
    val scrim = MaterialTheme.colorScheme.scrim
    val density = LocalDensity.current
    val context = LocalContext.current
    val locale = LocalConfiguration.current.locales[0]
    var px by remember { mutableIntStateOf(0) }
    var image by remember(key, item.generationModified) { mutableStateOf<ImageBitmap?>(null) }
    var failed by remember(key, item.generationModified) { mutableStateOf(false) }
    var attempt by remember(key, item.generationModified) { mutableIntStateOf(0) }
    LaunchedEffect(key, item.generationModified, px, attempt) {
        if (px == 0 || image != null) return@LaunchedEffect
        val loaded = try {
            thumbnails.load(item, px)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
        image = loaded
        failed = loaded == null
    }
    // Keyed on isTop too: the card under the top one comes up as the same card, and then offers its retry.
    DisposableEffect(key, item.generationModified, failed, isTop) {
        if (isTop) onRetryAvailable(if (failed) ({ failed = false; attempt++ }) else null)
        onDispose { if (isTop) onRetryAvailable(null) }
    }
    val bitmap = image
    DisposableEffect(key, bitmap != null) {
        if (bitmap != null) onShown(key, true)
        onDispose { onShown(key, false) }
    }
    val fullPx = with(density) { SwipeMotion.STAMP_FULL_DP.dp.toPx() }
    Box(
        modifier
            .clip(MaterialTheme.shapes.large)
            .background(MaterialTheme.colorScheme.surfaceContainerHighest)
            .onSizeChanged { px = maxOf(it.width, it.height) },
    ) {
        if (bitmap != null) {
            Image(bitmap, contentDescription = null, modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
        } else if (failed) {
            Text(
                stringResource(R.string.couldn_t_load_this_photo),
                Modifier.align(Alignment.TopCenter).padding(top = 88.dp, start = Spacing.xl, end = Spacing.xl),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Box(
            Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .height(140.dp)
                .background(Brush.verticalGradient(listOf(Color.Transparent, scrim.copy(alpha = 0.7f)))),
        )
        Row(
            Modifier
                .align(Alignment.TopStart)
                .padding(top = Spacing.lg, start = Spacing.lg)
                .background(scrim.copy(alpha = 0.68f), CircleShape)
                .padding(horizontal = Spacing.sm, vertical = Spacing.xs),
            horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(painterResource(R.drawable.ic_motion_photos_on), null, Modifier.size(14.dp), tint = colors.onFill)
            Text(stringResource(R.string.platform_live_photo), style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold, color = colors.onFill)
        }
        Row(
            Modifier.align(Alignment.BottomStart).fillMaxWidth().padding(start = Spacing.lg, end = Spacing.lg, bottom = Spacing.lg),
            verticalAlignment = Alignment.Bottom,
        ) {
            Text(
                Formatters.mediumDate(item.dateMs, locale),
                Modifier.weight(1f),
                style = MaterialTheme.typography.bodySmall,
                color = colors.onFill.copy(alpha = 0.85f),
            )
            Text(
                if (item.sizeBytes > 0) Formatters.fileSize(context, item.sizeBytes) else stringResource(R.string.size_unknown),
                style = MaterialTheme.typography.bodySmall,
                color = colors.onFill.copy(alpha = 0.85f),
            )
        }
        // Forward is the start side in both directions (mirrored with the layout), as in the swipe deck. Convert is the
        // forward, green action and Keep the neutral one (iOS `LivePhotoSwipeReview`).
        BoxWithConstraints(Modifier.fillMaxSize().padding(top = SwipeMotion.STAMP_TOP_PADDING, start = Spacing.xxl, end = Spacing.xxl)) {
            // Narrow enough that a long translation shrinks instead of covering the other stamp.
            val stampMax = maxWidth * 0.6f
            Stamp(
                text = stringResource(R.string.convert),
                color = colors.keepFill,
                maxWidth = stampMax,
                modifier = Modifier.align(Alignment.TopStart).graphicsLayer {
                    alpha = stampOpacities(drag().x, isRtl, fullPx).second
                },
            )
            Stamp(
                text = stringResource(R.string.keep_2),
                color = colors.neutralFill,
                maxWidth = stampMax,
                modifier = Modifier.align(Alignment.TopEnd).graphicsLayer {
                    alpha = stampOpacities(drag().x, isRtl, fullPx).first
                },
            )
        }
    }
}

@Composable
private fun Stamp(text: String, color: Color, maxWidth: Dp, modifier: Modifier) {
    val style = MaterialTheme.typography.headlineSmall
    Text(
        text,
        modifier = modifier
            .widthIn(max = maxWidth)
            .border(SwipeMotion.STAMP_STROKE, color, RoundedCornerShape(8.dp))
            .padding(horizontal = Spacing.lg, vertical = Spacing.sm),
        color = color,
        style = style,
        fontWeight = FontWeight.Bold,
        maxLines = 1,
        autoSize = TextAutoSize.StepBased(minFontSize = 12.sp, maxFontSize = style.fontSize),
    )
}

/** Keep the motion (start side), Undo, Convert (end side): the row mirrors with the layout, as the deck's gestures do. */
@Composable
private fun ReviewButtons(
    canConvert: Boolean,
    hasCard: Boolean,
    canUndo: Boolean,
    onKeep: () -> Unit,
    onUndo: () -> Unit,
    onConvert: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalTidyColors.current
    val showLabels = LocalDensity.current.fontScale < 1.5f
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(Spacing.xl), verticalAlignment = Alignment.Top) {
        // Keep shows the motion it keeps, Convert the motion it removes; Convert is the green forward action (iOS).
        ReviewButton(R.drawable.ic_motion_photos_on, stringResource(R.string.keep_2), colors.neutralFill, 60.dp, showLabels, hasCard, onKeep)
        ReviewButton(R.drawable.ic_undo, stringResource(R.string.undo), colors.neutralFill, 48.dp, showLabels, canUndo, onUndo)
        ReviewButton(R.drawable.ic_motion_photos_off, stringResource(R.string.convert), colors.keepFill, 60.dp, showLabels, canConvert, onConvert)
    }
}

@Composable
private fun ReviewButton(
    icon: Int,
    label: String,
    fill: Color,
    size: Dp,
    showLabel: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val colors = LocalTidyColors.current
    Column(
        Modifier
            .alpha(if (enabled) 1f else 0.4f)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(Spacing.xs),
    ) {
        Box(Modifier.size(size).clip(CircleShape).background(fill), contentAlignment = Alignment.Center) {
            Icon(painterResource(icon), label, Modifier.size(size * 0.45f), tint = colors.onFill)
        }
        if (showLabel) {
            Text(label, style = MaterialTheme.typography.labelSmall, color = colors.footnoteText, maxLines = 1, modifier = Modifier.clearAndSetSemantics { })
        }
    }
}

@Composable
private fun ReviewGrid(
    deck: MotionReviewDeck,
    keys: List<String>,
    byKey: Map<String, MediaItem>,
    thumbnails: ThumbnailLoader,
    deleteOriginals: Boolean,
    onToggle: (String) -> Unit,
    onDeleteOriginals: (Boolean) -> Unit,
    onConvertNow: () -> Unit,
    onKeepForLater: () -> Unit,
    onDiscard: () -> Unit,
    onStartOver: () -> Unit,
    startingConversion: Boolean,
) {
    val marked = deck.markedIds.size
    Column(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.weight(1f)) {
            item {
                Column(Modifier.padding(horizontal = Spacing.lg, vertical = Spacing.sm), verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                    if (marked > 0) {
                        Text(pluralStringResource(R.plurals.platform_n_live_photo_to_convert, marked, marked), style = MaterialTheme.typography.titleMedium)
                    } else {
                        Text(stringResource(R.string.nothing_marked_to_convert), style = MaterialTheme.typography.titleMedium)
                    }
                }
            }
            if (keys.isNotEmpty()) {
                item {
                    Text(
                        if (deleteOriginals) stringResource(
                            R.string.platform_s_1_tidybyte_saves_x_2_when_all_copies_are_saved_ios_asks_yo,
                            stringResource(R.string.a_new_smaller_copy_of_each_photo),
                            stringResource(R.string.the_original_photos),
                        ) else stringResource(R.string.cleanup_motion_explainer),
                        Modifier.padding(horizontal = Spacing.lg),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    DeleteOriginalsRow(deleteOriginals, enabled = LocalMediaChangesEnabled.current && !startingConversion, onChange = onDeleteOriginals)
                }
                items(keys, key = { it }) { key ->
                    val item = byKey[key] ?: return@items
                    ReviewRow(item, thumbnails, convert = deck.decisions[key] == true, enabled = LocalMediaChangesEnabled.current && !startingConversion) { onToggle(key) }
                }
            }
        }
        Column(Modifier.padding(horizontal = Spacing.lg, vertical = Spacing.sm), verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
            Button(onClick = onConvertNow, enabled = LocalMediaChangesEnabled.current && marked > 0 && !startingConversion, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.convert_now))
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                TextButton(onClick = onKeepForLater) { Text(stringResource(R.string.keep_for_later)) }
                TextButton(onClick = onDiscard, enabled = marked > 0 && !startingConversion) { Text(stringResource(R.string.discard)) }
                TextButton(onClick = onStartOver, enabled = !startingConversion) { Text(stringResource(R.string.start_over)) }
            }
        }
    }
}

/** Finds the switch in the render test. */
internal const val DELETE_ORIGINALS_SWITCH_TAG = "delete_originals_switch"

@Composable
private fun DeleteOriginalsRow(checked: Boolean, enabled: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .toggleable(value = checked, enabled = enabled, role = Role.Switch, onValueChange = onChange)
            .padding(horizontal = Spacing.lg),
        horizontalArrangement = Arrangement.spacedBy(Spacing.md),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(stringResource(R.string.delete_originals), Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        Switch(checked = checked, onCheckedChange = null, enabled = enabled, modifier = Modifier.testTag(DELETE_ORIGINALS_SWITCH_TAG))
    }
}

@Composable
private fun ReviewRow(item: MediaItem, thumbnails: ThumbnailLoader, convert: Boolean, enabled: Boolean, onToggle: () -> Unit) {
    val context = LocalContext.current
    val locale = LocalConfiguration.current.locales[0]
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .toggleable(value = convert, enabled = enabled, role = Role.Checkbox, onValueChange = { onToggle() })
            .padding(horizontal = Spacing.lg, vertical = Spacing.sm),
        horizontalArrangement = Arrangement.spacedBy(Spacing.md),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        MediaThumbnail(item, thumbnails, Modifier.size(60.dp).clip(RoundedCornerShape(8.dp)))
        Column(Modifier.weight(1f)) {
            Text(Formatters.mediumDate(item.dateMs, locale), style = MaterialTheme.typography.bodyMedium)
            Text(
                stringResource(if (convert) R.string.convert else R.string.keep_2),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                if (item.sizeBytes > 0) Formatters.fileSize(context, item.sizeBytes) else stringResource(R.string.size_unknown),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Checkbox(checked = convert, onCheckedChange = null, enabled = enabled)
    }
}

/** The preview opens only on request, and releases its player when dismissed. */
@OptIn(UnstableApi::class)
@Composable
private fun MotionReviewPlayer(file: File, onClose: () -> Unit) {
    val context = LocalContext.current
    var firstFrame by remember(file) { mutableStateOf(false) }
    var playbackFailed by remember(file) { mutableStateOf(false) }
    val player = remember(file) { ExoPlayer.Builder(context).build() }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle, player) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) player.pause()
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    DisposableEffect(player, file) {
        val listener = object : Player.Listener {
            override fun onRenderedFirstFrame() { firstFrame = true }
            override fun onPlayerError(error: PlaybackException) { playbackFailed = true }
        }
        player.addListener(listener)
        player.setMediaItem(Media3MediaItem.fromUri(Uri.fromFile(file)))
        player.prepare()
        player.playWhenReady = true
        onDispose { player.removeListener(listener); player.release() }
    }
    AlertDialog(
        onDismissRequest = onClose,
        text = {
            if (playbackFailed) {
                Text(stringResource(R.string.platform_couldn_t_load_the_video_it_may_still_be_in_icloud_please_try))
            } else {
                Box(Modifier.fillMaxWidth().height(240.dp), contentAlignment = Alignment.Center) {
                    // ContentFrame fits the video in the box at its own aspect ratio; a bare TextureView stretches it.
                    ContentFrame(
                        player,
                        Modifier.fillMaxSize().testTag(if (firstFrame) "motion_review_playing_frame" else "motion_review_preparing"),
                        surfaceType = SURFACE_TYPE_TEXTURE_VIEW,
                        shutter = {},
                    )
                    if (!firstFrame) CircularProgressIndicator()
                }
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text(stringResource(R.string.close)) } },
    )
}
