import SwiftUI
import UIKit

/// Live drag position of one card. A reference type so a drag frame
/// invalidates only the views that read `offset` (the top card), not the
/// deck body, its action bar, or the cards behind.
@Observable
@MainActor
final class CardMotion {
    var offset: CGSize
    var isDragging = false

    init(offset: CGSize = .zero) {
        self.offset = offset
    }

    func dragChanged(_ assetId: String, in session: SwipeSessionViewModel, translation: CGSize) {
        guard !session.isPerformingMutation, session.currentAsset?.id == assetId else { return }
        if !isDragging {
            isDragging = true
            HapticHelper.impact(.light)
        }
        offset = translation
    }

    func dragEnded(
        _ assetId: String, in session: SwipeSessionViewModel, direction: @autoclosure () -> SwipeDirection?,
        returnAnimation: Animation?, commit: (SwipeDirection) -> Void
    ) {
        isDragging = false
        // Undo can put another photo under the finger; a mutation can instead
        // leave the same photo stuck at its last accepted offset.
        guard !session.isPerformingMutation, session.currentAsset?.id == assetId,
              let direction = direction() else {
            withAnimation(returnAnimation) { offset = .zero }
            return
        }
        commit(direction)
    }
}

/// Owns the motion of the visible top card and any cards still leaving.
/// Animation completions refer to a particular flight, since an undo can
/// return and re-fling the same asset before its first animation completes.
@Observable
@MainActor
final class SwipeDeckFlights {
    struct Departure {
        let asset: AssetSummary
        let motion: CardMotion
    }

    private(set) var top = CardMotion()
    private(set) var departing: [Departure] = []
    var pendingAlbum: AssetSummary?

    func parkForAlbum(in session: SwipeSessionViewModel) {
        session.keepWithAlbum()
        pendingAlbum = session.pendingKeepAsset
    }

    // The new top is rendered before onChange reconciles its return. Use the
    // existing motion during that first render as well as during the spring.
    func topMotion(for id: String) -> CardMotion {
        departing.first { $0.asset.id == id }?.motion ?? top
    }

    func start(_ asset: AssetSummary, motion: CardMotion) {
        departing.removeAll { $0.asset.id == asset.id }
        departing.append(Departure(asset: asset, motion: motion))
    }

    func finish(_ motion: CardMotion) {
        departing.removeAll { $0.motion === motion }
    }

    func cardsChanged(
        visible: [AssetSummary], reduced: Bool, distance: CGFloat,
        animate: (Animation, () -> Void, @escaping () -> Void) -> Void
    ) {
        if let asset = pendingAlbum, !visible.contains(where: { $0.id == asset.id }) {
            pendingAlbum = nil
            let target = reduced ? .zero : SwipeDirection.album.flingOffset(from: .zero, distance: distance)
            let flying = CardMotion(offset: target)
            let fling = Animation.interpolatingSpring(duration: 0.35, bounce: 0, initialVelocity: 0)
            animate(reduced ? SwipeMotionStyle.fade : fling, { self.start(asset, motion: flying) }, { self.finish(flying) })
        }
        if let returning = departing.first(where: { $0.asset.id == visible.first?.id }) {
            let spring = Animation.spring(response: 0.35, dampingFraction: 0.8)
            animate(reduced ? SwipeMotionStyle.fade : spring, {
                // Keep the returning card's motion object. Resetting the unrelated,
                // already centered top motion would give SwiftUI no change to animate.
                self.top = returning.motion
                self.top.offset = .zero
                self.finish(returning.motion)
            }, {})
        } else if top.offset != .zero {
            top.offset = .zero
        }
    }
}

/// What a swipe does, and where the card flies when it commits.
enum SwipeDirection: Equatable {
    case delete, keep, album, skip

    /// Physical keys follow the same screen edges as swipes. SwiftUI must
    /// not remap keys that this method has already localized.
    func keyboardShortcut(isRightToLeft: Bool) -> KeyboardShortcut {
        let key: KeyEquivalent
        switch self {
        case .delete: key = isRightToLeft ? .rightArrow : .leftArrow
        case .keep: key = isRightToLeft ? .leftArrow : .rightArrow
        case .album: key = .upArrow
        case .skip: key = .downArrow
        }
        return KeyboardShortcut(key, modifiers: [], localization: .custom)
    }

    @MainActor
    static func keyboardDirection(for input: String, isRightToLeft: Bool) -> Self? {
        let key: KeyEquivalent
        switch input {
        case UIKeyCommand.inputLeftArrow: key = .leftArrow
        case UIKeyCommand.inputRightArrow: key = .rightArrow
        case UIKeyCommand.inputUpArrow: key = .upArrow
        case UIKeyCommand.inputDownArrow: key = .downArrow
        default: return nil
        }
        return [Self.delete, .keep, .album, .skip].first {
            $0.keyboardShortcut(isRightToLeft: isRightToLeft).key == key
        }
    }

    /// Fraction of the card width a drag must travel to commit.
    static let commitFraction: CGFloat = 0.4
    /// Predicted end translation (pt) that commits a short, fast flick.
    static let flickThreshold: CGFloat = 500

    /// The commit policy for a released drag; nil snaps the card back.
    /// Horizontal checks come first so an ambiguous diagonal drag resolves to
    /// keep/delete, not the album picker — the up-swipe only wins when the
    /// vertical motion is unambiguous.
    ///
    /// `isRightToLeft` mirrors the horizontal axis for Arabic and Hebrew. The
    /// gesture is a spatial metaphor for reading direction: in a left-to-right
    /// layout the card moves *forward* by going right, and in a right-to-left
    /// layout forward is leftward. Without this, an Arabic user's instinctive
    /// "keep" swipe would delete the photo — the one bug in this app that
    /// destroys data.
    ///
    /// The up-swipe's threshold is additionally capped by the card's height.
    ///
    /// The cap is a backstop, not a foldable rule: on both ordinary Duo poses
    /// the measured card area is wider than it is short (≈434×484 pt on the
    /// outer display → cap 173.6 vs width-derived 193.6; ≈560×757 pt on the
    /// inner → cap 224 vs 302.8), so it never engages there. It engages only on
    /// a genuinely squat card area — a small Stage Manager pane, or the largest
    /// Dynamic Type on the outer display, where the action bar eats the height
    /// — where a threshold larger than the card itself would make Add to Album
    /// unreachable. A non-positive height (no geometry yet) keeps the
    /// width-derived threshold.
    ///
    /// Cost, accepted and bounded: while the cap is engaged the vertical
    /// threshold is lower than the horizontal one, so an up-and-sideways drag
    /// that the shared threshold used to snap back could now file the photo.
    /// The dominance test in the album branch is what keeps that narrow — it
    /// requires the vertical travel to exceed the horizontal travel, which is
    /// exactly the "unambiguous" condition the horizontal-first ordering gave
    /// when both axes shared one threshold. With the cap inactive the test is
    /// implied by the branch order and changes nothing.
    static func resolve(
        translation: CGSize,
        predicted: CGSize,
        cardWidth: CGFloat,
        cardHeight: CGFloat,
        isRightToLeft: Bool = false
    ) -> SwipeDirection? {
        let threshold = cardWidth * commitFraction
        // Capped so the up-swipe stays reachable on a card shorter than a
        // width-derived fraction of itself; a non-positive height (no geometry
        // yet) keeps the width-derived value.
        let verticalThreshold = cardHeight > 0
            ? min(threshold, cardHeight * commitFraction)
            : threshold
        // +1 keeps the LTR behavior; -1 flips keep and delete onto the
        // opposite sides. The vertical (album) axis is unaffected — up is up.
        let forward: CGFloat = isRightToLeft ? -1 : 1
        let horizontal = translation.width * forward
        let predictedHorizontal = predicted.width * forward
        if horizontal > threshold || predictedHorizontal > flickThreshold { return .keep }
        if horizontal < -threshold || predictedHorizontal < -flickThreshold { return .delete }
        // Album also needs the vertical travel to dominate. Only reachable
        // difference when the cap engages (see above); with the cap inactive
        // the horizontal branch has already caught anything wider than it is
        // tall, so this is a no-op there.
        if translation.height < -verticalThreshold,
           abs(translation.height) > abs(horizontal) { return .album }
        if predicted.height < -flickThreshold { return .album }
        return nil
    }

    /// Opacities for the DELETE and KEEP stamps a live drag shows, mirrored on
    /// the same axis `resolve` uses so the stamp always names the action that
    /// will actually be committed. A direction-blind pair here is the one
    /// destructive mismatch left in the swipe flow: in an RTL layout a
    /// right-drag showed KEEP while `resolve` returned `.delete`.
    ///
    /// 150pt is the drag distance at which a stamp reaches full strength.
    /// The up-swipe's ALBUM stamp is not here on purpose: up is up in both
    /// directions, so it has no axis to mirror.
    static func stampOpacities(
        offset: CGSize,
        isRightToLeft: Bool
    ) -> (delete: Double, keep: Double) {
        let forward: CGFloat = isRightToLeft ? -1 : 1
        let horizontal = Double(offset.width * forward)
        return (
            delete: min(max(-horizontal / 150.0, 0), 1.0),
            keep: min(max(horizontal / 150.0, 0), 1.0)
        )
    }

    /// Off-screen end point for a card leaving in this direction, keeping the
    /// cross-axis position it was released at. Skip leaves downward, matching
    /// its down-arrow key.
    func flingOffset(from start: CGSize, distance: CGFloat, isRightToLeft: Bool = false) -> CGSize {
        // The card must fly the way the finger pushed it, which is the
        // mirrored direction in an RTL layout.
        let forward = isRightToLeft ? -distance : distance
        return switch self {
        case .keep: CGSize(width: forward, height: start.height)
        case .delete: CGSize(width: -forward, height: start.height)
        case .album: CGSize(width: start.width, height: -distance)
        case .skip: CGSize(width: start.width, height: distance)
        }
    }

    /// Release velocity expressed the way SwiftUI springs take it: fractions
    /// of the remaining travel per second, along the travel direction. Lets
    /// the fling carry the finger's speed instead of restarting from rest.
    static func relativeVelocity(_ velocity: CGSize, from start: CGSize, to target: CGSize) -> Double {
        let dx = target.width - start.width
        let dy = target.height - start.height
        let distance = hypot(dx, dy)
        guard distance > 1 else { return 0 }
        let along = (velocity.width * dx + velocity.height * dy) / distance
        return min(max(along / distance, 0), 10)
    }
}

// SwipeCardDeck: the swappable card stack and its action bar.
//
// Commit contract: a swipe applies its decision to the view model AT ONCE, so
// the next card is live immediately and a fast second swipe is never dropped.
// The outgoing card stays in the same ForEach (same id, so its image is not
// reloaded) as a "departing" card, flies off, and is removed when its
// animation completes. The drag writes `motion.offset` outside any animation
// so the card tracks the finger 1:1.
struct SwipeCardDeck: View {
    @Bindable var viewModel: SwipeSessionViewModel
    var albumSheetVisible = false
    /// Called when a delete is refused because the photo never showed.
    var onDeleteBlocked: () -> Void = {}
    /// Called after the trim editor saved a clip, with what it did.
    var onTrimFinished: (TrimOutcome) -> Void = { _ in }

    /// One rendered card: `depth` 0 is the top card, nil a departing one.
    private struct DeckSlot: Identifiable {
        let asset: AssetSummary
        let depth: Int?
        let motion: CardMotion?
        var id: String { asset.id }
    }

    @State private var flights = SwipeDeckFlights()
    private var motion: CardMotion { flights.top }
    @State private var deckSize: CGSize = .zero
    /// True while the top card is pinch-zoomed: the swipe drag yields so a
    /// one-finger drag pans the photo instead of committing a swipe.
    @State private var isTopCardZoomed = false
    /// Monotonic counter driving CardView's "Zoom" accessibility action.
    @State private var zoomToggleRequest = 0
    @State private var playRequest = 0
    @State private var retryRequest = 0
    /// Ids of cards whose image is on screen. Delete stays off for a card that
    /// never showed its photo (still loading, or the iCloud download failed).
    @State private var shownAssetIds: Set<String> = []
    /// The video the trim editor is open for.
    @State private var trimTarget: AssetSummary?

    private var canDeleteTopCard: Bool {
        guard let id = viewModel.currentAsset?.id else { return false }
        return shownAssetIds.contains(id)
    }
    /// Settings > Reduce Swipe Motion (follows iOS Reduce Motion until set).
    @Environment(\.reduceSwipeMotion) private var reduceSwipeMotion
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    @ScaledMetric(relativeTo: .body) private var primaryDiameter = ScaledSize.actionButton
    /// Mirrors the swipe deck's horizontal axis for Arabic and Hebrew. See
    /// `SwipeDirection.resolve` — without this, "swipe to keep" would delete.
    @Environment(\.layoutDirection) private var layoutDirection
    private var isRightToLeft: Bool { layoutDirection == .rightToLeft }
    /// Pixel density of the deck's own display, for the render target below.
    /// Taken from the environment rather than the screen, so it follows the
    /// window the deck is actually in.
    @Environment(\.displayScale) private var displayScale

    /// The deck's own render size in pixels: the measured card area times the
    /// display scale. This is the one target every image request in the session
    /// is sized from — the prefetch, the card's full-size load, and the cache
    /// release — so a resize (fold, unfold, Split View, Stage Manager) re-sizes
    /// the decode instead of leaving it pinned to the device screen.
    private var renderTarget: CGSize {
        CGSize(width: deckSize.width * displayScale, height: deckSize.height * displayScale)
    }

    /// The card animations: springs and flings, or a short fade when Reduce
    /// Swipe Motion is on.
    private func cardAnimation(_ base: Animation) -> Animation {
        reduceSwipeMotion ? SwipeMotionStyle.fade : base
    }

    private var canUndo: Bool {
        !viewModel.undoStack.isEmpty && !viewModel.isDeletingBatch && !viewModel.isPerformingMutation
    }

    /// Far enough that a card, rotated, clears the screen from the deck center.
    private var flingDistance: CGFloat {
        deckSize == .zero ? 1000 : deckSize.width + deckSize.height
    }

    /// Stack (back to front) then departing cards on top. A card that is both
    /// visible and still departing (undo mid-fling) renders as visible.
    private var slots: [DeckSlot] {
        let visible = viewModel.visibleCards
        let visibleIds = Set(visible.map(\.id))
        let stack = visible.enumerated().reversed().map { index, asset in
            DeckSlot(asset: asset, depth: index, motion: index == 0 ? flights.topMotion(for: asset.id) : nil)
        }
        return stack + flights.departing.compactMap { flight in
            guard !visibleIds.contains(flight.asset.id) else { return nil }
            return DeckSlot(asset: flight.asset, depth: nil, motion: flight.motion)
        }
    }

    var body: some View {
        GeometryReader { proxy in
            // Derive button sizes during layout. Sizing from deckSize would
            // change the image render target just after the first prefetch.
            VStack(spacing: 0) {
                cardStack
                    .readableWidth(560)
                    .padding(.horizontal, Spacing.lg)
                    .padding(.top, Spacing.sm)

                actionBar(width: proxy.size.width - 2 * Spacing.lg)
                    .padding(.horizontal, Spacing.lg)
                    .padding(.top, Spacing.md)
                    .padding(.bottom, Spacing.sm)
            }
        }
        // A resize and display-scale change can arrive within one frame.
        // SwiftUI throttles repeated onChange callbacks in that frame, which
        // can leave prefetch pinned to the previous display's pixel size.
        .task(id: renderTarget) { [renderTarget] in
            guard !Task.isCancelled else { return }
            viewModel.updateRenderTarget(renderTarget)
        }
        .background {
            SwipeArrowCommands(active: !viewModel.showAlbumPicker && !albumSheetVisible, canHandle: { keyboardDecision(for: $0) != nil }) { input in
                guard let direction = keyboardDecision(for: input) else { return }
                commit(direction)
            }
            // Keep a mounted UIKit view with real geometry for first responder.
            // The view itself opts out of touch and accessibility hit testing.
            .frame(width: 1, height: 1)
        }
        .fullScreenCover(item: $trimTarget) { asset in
            VideoTrimEditorView(
                asset: asset,
                deleteOriginal: { trim in
                    await viewModel.replaceCurrentWithTrimmedClip(trim, originalId: asset.id)
                },
                onFinish: finishTrim
            )
        }
        .onAppear {
            // Warm the Taptic Engine so the drag-start impact is not the one
            // that pays for spinning it up.
            HapticHelper.prepare(.light)
            HapticHelper.prepare(.heavy)
        }
        .onChange(of: viewModel.currentIndex) {
            // The deck advanced (swipe/skip/undo/album confirm) — the deck owns
            // the zoom flag, so clear it here rather than trusting the outgoing
            // card's callback (whose onZoomChanged prop is already nil by
            // teardown time). Resetting the request counter also stops a
            // promoted card from re-firing a stale VoiceOver zoom request.
            isTopCardZoomed = false
            zoomToggleRequest = 0
            playRequest = 0
            retryRequest = 0
            motion.isDragging = false
            flights.cardsChanged(visible: viewModel.visibleCards, reduced: reduceSwipeMotion, distance: flingDistance) {
                animation, changes, completion in
                withAnimation(animation, completionCriteria: .logicallyComplete, changes, completion: completion)
            }
        }
        .onChange(of: isTopCardZoomed) {
            // Zoom engaged mid-swipe-drag: the in-flight drag tears down
            // without onEnded, so snap the card back instead of leaving it
            // tilted with no swipe committed.
            if isTopCardZoomed {
                motion.isDragging = false
                snapBack()
            }
        }
        .onChange(of: deckSize) {
            // A live resize (fold/unfold, Split View, Stage Manager) invalidates
            // the geometry an in-flight drag was measured against: the offset
            // was computed for the old card rect, so the card would stay
            // translated and rotated for a size it no longer has. End the drag
            // and bring the card home. A zoomed card re-clamps its own pan
            // against the new frame (see CardView's frame observer).
            guard motion.isDragging || motion.offset != .zero else { return }
            motion.isDragging = false
            snapBack()
        }
    }

    private func keyboardDecision(for input: String) -> SwipeDirection? {
        guard !decisionsDisabled, !viewModel.showAlbumPicker, !albumSheetVisible,
              !isTopCardZoomed, !motion.isDragging,
              let direction = SwipeDirection.keyboardDirection(for: input, isRightToLeft: isRightToLeft),
              direction != .delete || canDeleteTopCard else { return nil }
        return direction
    }

    // MARK: - Card Stack

    private var cardStack: some View {
        GeometryReader { geometry in
            ZStack {
                ForEach(slots) { slot in
                    let isTop = slot.depth == 0
                    let depth = CGFloat(slot.depth ?? 0)
                    let asset = slot.asset

                    CardView(
                        asset: asset,
                        photoService: viewModel.photoService,
                        isTopCard: isTop,
                        renderTarget: renderTarget,
                        reviewReason: isTop ? viewModel.reviewReason : nil,
                        motion: slot.motion,
                        isRightToLeft: isRightToLeft,
                        zoomToggleRequest: isTop ? zoomToggleRequest : 0,
                        playRequest: isTop ? playRequest : 0,
                        retryRequest: isTop ? retryRequest : 0,
                        onZoomChanged: isTop ? { isTopCardZoomed = $0 } : nil,
                        onSwipeDragChanged: handleDragChanged,
                        onSwipeDragEnded: handleDragEnded,
                        onImageShown: { shownAssetIds.insert($0) },
                        onTrim: canTrim(asset, isTop: isTop) ? { trimTarget = asset } : nil,
                        isCovered: trimTarget != nil
                    )
                    // Scoped so the stack shift animates on every path (swipe,
                    // skip, undo, album confirm) without touching the drag.
                    // Reduce Swipe Motion: the stack stays still, and a decided
                    // card fades out where it is.
                    .animation(cardAnimation(.smooth(duration: 0.3))) {
                        $0.scaleEffect(reduceSwipeMotion ? 1 : 1.0 - depth * 0.05)
                            .offset(y: reduceSwipeMotion ? 0 : depth * 10)
                    }
                    .opacity(reduceSwipeMotion && slot.depth == nil ? 0 : 1)
                    .transition(reduceSwipeMotion ? .opacity : .stateTransition)
                    // No `.gesture` here on purpose. A drag attached above
                    // CardView is starved: the card's own pinch holds the touch
                    // and the deck never sees `onChanged`. The swipe is relayed
                    // from CardView's gesture graph instead.
                    .allowsHitTesting(isTop && !viewModel.isPerformingMutation)
                    .accessibilityElement(children: .ignore)
                    .accessibilityHidden(!isTop)
                    .accessibilityLabel(isTop ? accessibilityLabel(for: asset) : Text(""))
                    .accessibilityActions {
                        if isTop {
                            Button("Delete") { commit(.delete) }
                            Button("Keep") { commit(.keep) }
                            Button("Add to Album") { commit(.album) }
                            Button("Skip") { commit(.skip) }
                            if canUndo {
                                Button("Undo") { undo() }
                            }
                            if !shownAssetIds.contains(asset.id) {
                                Button("Try Loading Again") { retryRequest += 1 }
                            }
                            if canTrim(asset, isTop: isTop) {
                                Button("Trim Video") { trimTarget = asset }
                            }
                        }
                        if let playback = Self.playbackAction(isTop: isTop, mediaType: asset.mediaType,
                                                              isLivePhoto: asset.isLivePhoto, perform: { playRequest += 1 }) {
                            playback
                        }
                        if isTop && asset.mediaType != .video {
                            Button(isTopCardZoomed ? "Zoom Out" : "Zoom In") { zoomToggleRequest += 1 }
                        }
                    }
                }
            }
            .frame(width: geometry.size.width, height: geometry.size.height)
            .onGeometryChange(for: CGSize.self) { $0.size } action: { newSize in
                deckSize = newSize
            }
        }
    }

    // MARK: - Swipe Drag (relayed from CardView)

    /// Relay for the top card's drag. The gesture itself lives on `CardView`
    /// (see `unifiedDrag`), because a drag attached anywhere above it is starved
    /// of every `onChanged` by the card's own pinch.
    private func handleDragChanged(_ assetId: String, _ translation: CGSize) {
        motion.dragChanged(assetId, in: viewModel, translation: translation)
    }

    private func handleDragEnded(_ assetId: String, _ value: DragGesture.Value, cardSize: CGSize) {
        motion.dragEnded(
            assetId, in: viewModel,
            direction: isTopCardZoomed ? nil : SwipeDirection.resolve(
                translation: value.translation, predicted: value.predictedEndTranslation,
                cardWidth: cardSize.width, cardHeight: cardSize.height, isRightToLeft: isRightToLeft
            ),
            returnAnimation: cardAnimation(.spring(response: 0.4, dampingFraction: 0.7))
        ) { commit($0, velocity: value.velocity) }
    }

    // MARK: - Commit

    /// The one path for every swipe, button, arrow key and VoiceOver action.
    private func commit(_ direction: SwipeDirection, velocity: CGSize = .zero) {
        guard viewModel.hasMoreCards, !viewModel.isPerformingMutation,
              let asset = viewModel.currentAsset else { return }
        motion.isDragging = false
        // Any fresh decision supersedes a card parked for the album picker (the
        // picker was dismissed without a choice), so it is not flung twice.
        flights.pendingAlbum = nil

        if direction == .delete, !canDeleteTopCard {
            // The photo never showed: refuse the delete and snap back.
            HapticHelper.notification(.warning)
            onDeleteBlocked()
            snapBack()
            return
        }
        HapticHelper.impact(direction == .skip ? .light : .heavy)

        if direction == .album {
            // Filing is an explicit choice: the card stays on top until the
            // picker resolves, and leaves (or stays) with the view model.
            snapBack()
            flights.parkForAlbum(in: viewModel)
            return
        }

        let start = motion.offset
        // Reduce Swipe Motion: the card fades out where it is.
        let target = reduceSwipeMotion
            ? start
            : direction.flingOffset(from: start, distance: flingDistance, isRightToLeft: isRightToLeft)
        let flying = CardMotion(offset: target)
        let fling = Animation.interpolatingSpring(
            duration: 0.35,
            bounce: 0,
            initialVelocity: SwipeDirection.relativeVelocity(velocity, from: start, to: target)
        )
        withAnimation(cardAnimation(fling), completionCriteria: .logicallyComplete) {
            flights.start(asset, motion: flying)
            motion.offset = .zero
            switch direction {
            case .delete: viewModel.swipeLeft()
            case .keep: viewModel.swipeRight()
            case .skip: viewModel.skip()
            case .album: break
            }
        } completion: {
            flights.finish(flying)
        }
    }

    // MARK: - Trim

    private func canTrim(_ asset: AssetSummary, isTop: Bool) -> Bool {
        isTop && asset.mediaType == .video && !decisionsDisabled
    }

    private func finishTrim(_ outcome: TrimOutcome) {
        switch outcome {
        case .replaced:
            // The original left the deck in place, so `currentIndex` did not
            // change and its observer will not reset the card state: do it here.
            isTopCardZoomed = false
            zoomToggleRequest = 0
            playRequest = 0
            retryRequest = 0
            motion.isDragging = false
            motion.offset = .zero
        case .savedNew(let trim), .originalKept(let trim):
            // The original stays on top for a keep or delete decision.
            viewModel.recordSavedClip(clipId: trim.clipId)
        }
        onTrimFinished(outcome)
    }

    private func snapBack() {
        withAnimation(cardAnimation(.spring(response: 0.4, dampingFraction: 0.7))) {
            motion.offset = .zero
        }
    }

    private func undo() {
        guard canUndo else { return }
        Task { await viewModel.undo() }
    }

    // MARK: - Accessibility

    static func playbackAction(isTop: Bool, mediaType: MediaType, isLivePhoto: Bool, perform: @escaping () -> Void) -> Button<Text>? {
        guard isTop else { return nil }
        if mediaType == .video { return Button("Play Video", action: perform) }
        if isLivePhoto { return Button("Live Photo", action: perform) }
        return nil
    }

    private func accessibilityLabel(for asset: AssetSummary) -> Text {
        var parts: [String] = [asset.mediaType == .video ? L10n.string("Video") : L10n.string("Photo")]
        if let date = asset.creationDate {
            parts.append(Formatters.mediumDate(date))
        }
        parts.append(asset.displaySize)
        if asset.id == viewModel.currentAsset?.id, let reason = viewModel.reviewReason { parts.append(reason) }
        if asset.isFavorite { parts.append(L10n.string("Favorite")) }
        if asset.isLivePhoto { parts.append(L10n.string("Live Photo.")) }
        if !asset.isLocallyAvailable { parts.append(L10n.string("In iCloud.")) }
        if !shownAssetIds.contains(asset.id) { parts.append(L10n.string("Not loaded yet. Delete is off until it shows.")) }
        return Text(parts.joined(separator: ", "))
    }

    // MARK: - Action Bar

    /// Off when no card is left or a change is running. Undo has its own state.
    private var decisionsDisabled: Bool {
        !viewModel.hasMoreCards || viewModel.isPerformingMutation
    }

    private func actionBar(width: CGFloat) -> some View {
        let metrics = SwipeActionMetrics(width: width, preferredDiameter: primaryDiameter)
        return HStack(spacing: metrics.spacing) {
            Button {
                commit(.delete)
            } label: {
                actionButtonLabel(
                    systemImage: "xmark",
                    title: "Delete",
                    size: metrics.primary,
                    font: .title2.bold(),
                    background: Color.destructiveFill
                )
            }
            .disabled(decisionsDisabled || !canDeleteTopCard)
            .opacity(canDeleteTopCard ? 1 : 0.4)
            .accessibilityLabel("Delete")
            .accessibilityHint("Marks this photo for deletion and shows the next one")

            Button {
                commit(.skip)
            } label: {
                actionButtonLabel(
                    systemImage: "forward.fill",
                    title: "Skip",
                    size: metrics.secondary,
                    font: .title3,
                    background: Color.neutralFill
                )
            }
            .disabled(decisionsDisabled)
            .accessibilityLabel("Skip")
            .accessibilityHint("Leaves this photo unchanged and won't show it in Not Swiped Yet unless reset")

            // In the middle of the row, under the photo, as in the Live Photo review.
            Button {
                undo()
            } label: {
                actionButtonLabel(
                    systemImage: "arrow.uturn.backward",
                    title: "Undo",
                    size: metrics.secondary,
                    font: .title3,
                    background: Color.neutralFill
                )
            }
            .keyboardShortcut("z", modifiers: .command)
            .disabled(!canUndo)
            .opacity(canUndo ? 1 : 0.4)
            .accessibilityLabel("Undo")
            .accessibilityHint("Reverts your last swipe")

            // Add to Album button — same as an up-swipe
            Button {
                commit(.album)
            } label: {
                actionButtonLabel(
                    systemImage: "folder.badge.plus",
                    title: "Album",
                    size: metrics.secondary,
                    font: .title3,
                    background: Color.actionFill
                )
            }
            .disabled(decisionsDisabled)
            .accessibilityLabel("Add to Album")
            .accessibilityHint("Opens the album picker to file this photo")

            Button {
                commit(.keep)
            } label: {
                actionButtonLabel(
                    systemImage: "checkmark",
                    title: "Keep",
                    size: metrics.primary,
                    font: .title2.bold(),
                    background: Color.successFill
                )
            }
            .disabled(decisionsDisabled)
            .accessibilityLabel("Keep")
            .accessibilityHint("Keeps this photo without prompting")
        }
    }

    private func actionButtonLabel(
        systemImage: String,
        title: LocalizedStringKey,
        size: CGFloat,
        font: Font,
        background: Color
    ) -> some View {
        VStack(spacing: Spacing.xs) {
            Image(systemName: systemImage)
                .font(font)
                .foregroundStyle(.white)
                .dynamicTypeSize(...DynamicTypeSize.xxxLarge)
                .frame(width: size, height: size)
                .background(background)
                .clipShape(Circle())
            if !dynamicTypeSize.isAccessibilitySize {
                Text(title)
                    .font(.caption2.weight(.medium))
                    .foregroundStyle(Color.footnoteText)
                    .lineLimit(2)
                    .minimumScaleFactor(0.8)
                    .multilineTextAlignment(.center)
            }
        }
        .frame(width: size)
        .contentShape(Rectangle())
    }
}

/// Fit the controls themselves before distributing spare space. At accessibility
/// sizes the five circles alone can exceed the screen even at zero spacing.
struct SwipeActionMetrics {
    let primary: CGFloat
    let secondary: CGFloat
    let spacing: CGFloat

    init(width: CGFloat, preferredDiameter: CGFloat) {
        let minimumGap = Spacing.xs
        let ratio = ScaledSize.secondaryActionButton / ScaledSize.actionButton
        let usable = width - 4 * minimumGap
        let limit = min(usable / (2 + 3 * ratio), (usable - 3 * 44) / 2)
        let preferred = min(preferredDiameter, ScaledSize.actionButton * ScaledSize.maxScale)
        primary = max(44, min(preferred, limit).rounded(.down))
        secondary = max(44, (primary * ratio).rounded(.down))
        spacing = min(Spacing.xxxl, max(minimumGap, (width - 2 * primary - 3 * secondary) / 4))
    }
}

/// A responder scoped to the mounted swipe deck, not the app window. Since
/// iOS 15 ordinary shortcuts and key handlers can lose unmodified arrows to
/// focus navigation; these four deck commands explicitly take priority.
private struct SwipeArrowCommands: UIViewRepresentable {
    let active: Bool
    let canHandle: (String) -> Bool
    let onArrow: (String) -> Void

    func makeUIView(context: Context) -> Responder {
        let view = Responder()
        view.isAccessibilityElement = false
        view.accessibilityElementsHidden = true
        return view
    }

    func updateUIView(_ view: Responder, context: Context) {
        view.canHandle = canHandle
        view.onArrow = onArrow
        view.active = active && context.environment.isEnabled
    }

    static func dismantleUIView(_ view: Responder, coordinator: ()) {
        view.active = false
        view.canHandle = nil
        view.onArrow = nil
    }

    final class Responder: UIView {
        var canHandle: ((String) -> Bool)?
        var onArrow: ((String) -> Void)?
        var active = false {
            didSet {
                guard active != oldValue else { return }
                if active {
                    requestInitialResponder()
                } else {
                    needsInitialFocus = false
                    if isFirstResponder { resignFirstResponder() }
                }
            }
        }

        private var needsInitialFocus = false

        override func point(inside point: CGPoint, with event: UIEvent?) -> Bool { false }

        override var canBecomeFirstResponder: Bool { active && !assistiveNavigation }
        private var assistiveNavigation: Bool {
            UIAccessibility.isVoiceOverRunning || UIAccessibility.isSwitchControlRunning
        }

        private var acceptsArrow: Bool {
            guard active, isFirstResponder, !assistiveNavigation,
                  let window, window.isKeyWindow else { return false }
            // Never prioritize actions behind a sheet, an alert, or another window.
            return window.rootViewController?.presentedViewController == nil
        }

        private lazy var arrows: [UIKeyCommand] = [
            UIKeyCommand.inputLeftArrow, UIKeyCommand.inputRightArrow,
            UIKeyCommand.inputUpArrow, UIKeyCommand.inputDownArrow
        ].map { input in
            let command = UIKeyCommand(input: input, modifierFlags: [], action: #selector(Responder.handleArrow(_:)))
            command.wantsPriorityOverSystemBehavior = true
            command.allowsAutomaticLocalization = false
            command.allowsAutomaticMirroring = false
            if #available(iOS 26, *) { command.repeatBehavior = .nonRepeatable }
            return command
        }

        override var keyCommands: [UIKeyCommand]? {
            // Do not snapshot loading or image readiness in UIKit's command list.
            // canPerformAction and the handler validate the current card instead.
            guard active, !assistiveNavigation else { return nil }
            return arrows
        }

        override func canPerformAction(_ action: Selector, withSender sender: Any?) -> Bool {
            if action == #selector(Responder.handleArrow(_:)) {
                guard acceptsArrow else { return false }
                if let input = (sender as? UIKeyCommand)?.input { return canHandle?(input) == true }
                return true
            }
            return super.canPerformAction(action, withSender: sender)
        }

        override func didMoveToWindow() {
            super.didMoveToWindow()
            let center = NotificationCenter.default
            center.removeObserver(self, name: UIWindow.didBecomeKeyNotification, object: nil)
            center.removeObserver(self, name: UIApplication.didBecomeActiveNotification, object: nil)
            if let window {
                center.addObserver(self, selector: #selector(retryInitialFocus(_:)),
                                   name: UIWindow.didBecomeKeyNotification, object: window)
                center.addObserver(self, selector: #selector(retryInitialFocus(_:)),
                                   name: UIApplication.didBecomeActiveNotification, object: nil)
                if active { requestInitialResponder() }
            } else {
                needsInitialFocus = false
                if isFirstResponder { resignFirstResponder() }
            }
        }

        private func requestInitialResponder() {
            needsInitialFocus = true
            attemptInitialFocus()
        }

        @objc private func retryInitialFocus(_ notification: Notification) {
            // Permission dialogs can leave the deck mounted before its window is key.
            // Retry only an outstanding mount/activation request, never on card changes
            // or after a different control intentionally took focus.
            if needsInitialFocus { attemptInitialFocus() }
        }

        private func attemptInitialFocus() {
            Task { @MainActor [weak self] in
                guard let self, needsInitialFocus else { return }
                let windowIsKey = window?.isKeyWindow == true
                let presentsOverlay = window?.rootViewController?.presentedViewController != nil
                let eligible = canBecomeFirstResponder
                #if DEBUG
                if ProcessInfo.processInfo.arguments.contains("-uitest-photo-review") {
                    print("Swipe keyboard focus: key=\(windowIsKey), overlay=\(presentsOverlay), eligible=\(eligible)")
                }
                #endif
                guard windowIsKey, !presentsOverlay, eligible else { return }
                let acquired = isFirstResponder || becomeFirstResponder()
                if acquired { needsInitialFocus = false }
                #if DEBUG
                if ProcessInfo.processInfo.arguments.contains("-uitest-photo-review") {
                    print("Swipe keyboard focus acquired: \(acquired)")
                }
                #endif
            }
        }

        @objc private func handleArrow(_ command: UIKeyCommand) {
            #if DEBUG
            if ProcessInfo.processInfo.arguments.contains("-uitest-photo-review") {
                print("Swipe keyboard command delivered; acceptsArrow=\(acceptsArrow)")
            }
            #endif
            guard acceptsArrow, let input = command.input, command.modifierFlags.isEmpty,
                  canHandle?(input) == true else { return }
            onArrow?(input)
        }
    }
}
