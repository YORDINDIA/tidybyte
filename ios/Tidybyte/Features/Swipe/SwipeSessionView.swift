import SwiftUI

struct SwipeSessionView: View {
    @Bindable var viewModel: SwipeSessionViewModel
    @Environment(\.dismiss) private var dismiss
    @Environment(LibraryChangeMonitor.self) private var libraryMonitor
    @Environment(AppNavigation.self) private var appNavigation
    /// The app-wide handler `RootView` injects, so the empty-state permission
    /// block offers the same ask the tab gate does.
    @Environment(PhotoPermissionHandler.self) private var permissionHandler
    /// The progress bar is the one animation on this screen that ignored
    /// Reduce Motion; read it here so the bar matches the deck and completion
    /// animations.
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    /// Single transient-message channel. Warnings and the one-time zoom
    /// hint both surface here so they can never stack or overlap.
    @State private var toast: ToastMessage?
    /// Drives the shared pre-prompt explainer when the empty state has to ask
    /// for access rather than hand the user off to Settings.
    @State private var showPermissionPrimer = false
    @AppStorage(AppPreferences.Key.hasSeenZoomHint) private var hasSeenZoomHint = false
    @State private var showSwipeGuide = false
    // Keep the arrow key responder inactive until UIKit finishes dismissing.
    @State private var guideVisible = false
    @State private var confirmStartOver = false
    /// The presentation binding can reset before UIKit finishes dismissing.
    @State private var albumSheetVisible = false

    var body: some View {
        let isBootstrapping = !viewModel.hasLoadedInitialAssets || viewModel.isLoading

        VStack(spacing: 0) {
            // Progress bar
            progressBar
            if viewModel.filter == .worstShots, viewModel.skippedAnalysisCount > 0 {
                Text(L10n.format("%lld photo could not be scored from a local image.",
                                 fallback: "%lld photos could not be scored from a local image.",
                                 viewModel.skippedAnalysisCount))
                    .font(.caption).foregroundStyle(.secondary).padding(.horizontal, Spacing.lg)
            }

            if isBootstrapping {
                Spacer()
                if viewModel.filter == .worstShots {
                    ProgressView("Scoring photos", value: viewModel.analysisProgress)
                        .padding(.horizontal, Spacing.xxl)
                    Button("Cancel") { viewModel.cancelLoading(); dismiss() }
                        .frame(minHeight: 44)
                } else if viewModel.filter == .largestFirst {
                    // Reads every file size on a cold cache, which can take a
                    // minute or two on a large library: offer a way out.
                    ProgressView("Loading photos...")
                    Button("Cancel") { viewModel.cancelLoading(); dismiss() }
                        .frame(minHeight: 44)
                } else {
                    ProgressView("Loading photos...")
                }
                Spacer()
            } else if viewModel.visibleCards.isEmpty, !viewModel.showCompletion {
                // While the completion screen pushes, the deck stays mounted
                // so the last card's fling plays out instead of vanishing.
                // Scrolls at large text sizes; centered when it fits.
                GeometryReader { proxy in
                    ScrollView {
                        emptyState
                            .frame(maxWidth: .infinity)
                            .frame(minHeight: proxy.size.height)
                    }
                }
            } else {
                // The card stack and its action bar live in their own view so a
                // drag frame re-renders only the deck, not this whole screen.
                // A delete swipe shows no toast: it is the most common action
                // here, and a banner at the top covered the next photo's badges
                // (Favorite among them). Undo stays in the action bar.
                SwipeCardDeck(viewModel: viewModel, albumSheetVisible: albumSheetVisible, onDeleteBlocked: {
                    toast = ToastMessage(text: L10n.string("Delete is off until the photo loads."), systemImage: "hourglass", style: .warning)
                }, onTrimFinished: { outcome in
                    toast = .success(text: outcome.message, systemImage: "scissors")
                })
                .disabled(showSwipeGuide || guideVisible)
            }
        }
        .task(id: ReviewReasonTaskID(asset: viewModel.currentAsset, generation: libraryMonitor.generation, completion: viewModel.showCompletion)) {
            await viewModel.refreshReviewReason()
        }
        .onChange(of: permissionHandler.permissionState) { _, newState in
            // Returning from Settings with access fixed is exactly the step the
            // recovery card asks for, so re-read here instead of making the user
            // also find Try Again. Only an access-empty deck reloads; a deck that
            // is merely finished keeps its completion state.
            guard viewModel.emptyReason != nil,
                  newState == .authorized || newState == .limited else { return }
            Task { await reloadEmptyDeck() }
        }
        .onChange(of: libraryMonitor.generation) { _, _ in
            // Widening a limited selection (or any library change) bumps the
            // generation. An access-empty deck re-reads so the photos the user
            // just shared show up without a second manual step.
            guard viewModel.emptyReason != nil else { return }
            Task { await reloadEmptyDeck() }
        }
        // Kept alongside the observer above: that one is debounced and depends on
        // change details arriving, while this fires deterministically when the
        // system limited-library picker is dismissed.
        .onReceive(NotificationCenter.default.publisher(for: .photoLibrarySelectionDidChange)) { _ in
            guard viewModel.emptyReason != nil else { return }
            Task { await reloadEmptyDeck() }
        }
        .toast($toast)
        .onChange(of: viewModel.errorMessage) { _, newValue in
            if newValue != nil { toast = nil }
        }
        .photoPermissionPrimer(isPresented: $showPermissionPrimer, permissionHandler: permissionHandler)
        .localizedNavigationTitle("Swipe Session")
        .navigationBarTitleDisplayMode(.inline)
        .navigationBarBackButtonHidden(true)
        .toolbar(.hidden, for: .tabBar)
        .toolbar {
            ToolbarItem(placement: .principal) {
                // Preserve progress when the guide and pending count need
                // the room normally occupied by the session title.
                if viewModel.assets.isEmpty {
                    Text("Swipe Session").font(.headline)
                } else {
                    let count = Text("\(min(viewModel.currentIndex + 1, viewModel.assets.count)) of \(viewModel.assets.count)")
                    ViewThatFits {
                        VStack(spacing: 0) {
                            Text("Swipe Session").font(.headline)
                            count.font(.caption.monospacedDigit()).foregroundStyle(.secondary)
                        }
                        count.font(.subheadline.monospacedDigit())
                            .lineLimit(1)
                            .minimumScaleFactor(0.75)
                    }
                    .accessibilityElement(children: .combine)
                }
            }
            ToolbarItem(placement: .topBarLeading) {
                Button {
                    HapticHelper.impact(.light)
                    if viewModel.hasPendingDeletions {
                        // Route through the end-session review so pending deletions
                        // aren't silently dropped (they were never committed).
                        Task { await viewModel.endSession() }
                    } else {
                        viewModel.cancelLoading()
                        // Nothing marked for deletion — release the prefetch cache
                        // first (SWIPE-01) and dismiss cleanly.
                        Task { await viewModel.stopAllCaching() }
                        dismiss()
                    }
                } label: {
                    if viewModel.hasPendingDeletions {
                        Image(systemName: "chevron.backward")
                    } else {
                        HStack(spacing: Spacing.xs) {
                            Image(systemName: "chevron.backward")
                            Text("Exit")
                        }
                    }
                }
                .accessibilityLabel("Exit")
                .accessibilityHint(viewModel.hasPendingDeletions
                    ? "Ends the session and reviews pending deletions"
                    : "Returns to the swipe home")
            }
            if !isBootstrapping, viewModel.hasMoreCards {
                ToolbarItem(placement: .topBarTrailing) {
                    Button {
                        showSwipeGuide = true
                    } label: {
                        Label("Swipe Guide", systemImage: "questionmark.circle")
                    }
                    .accessibilityIdentifier("swipe-session-guide")
                }
            }
            if viewModel.hasPendingDeletions {
                ToolbarItem(placement: .topBarTrailing) {
                    Button {
                        HapticHelper.impact(.light)
                        Task { await viewModel.endSession() }
                    } label: {
                        HStack(spacing: Spacing.xs) {
                            Image(systemName: "trash.fill")
                                .font(.caption.bold())
                            Text(verbatim: "\(viewModel.pendingDeletionIds.count)")
                                .font(.subheadline.bold().monospacedDigit())
                        }
                        .padding(.horizontal, Spacing.sm)
                        .padding(.vertical, 4)
                        .background(Color.destructiveFill, in: Capsule())
                        .foregroundStyle(.white)
                    }
                    .disabled(viewModel.isDeletingBatch)
                    .accessibilityLabel("Review Marked Items")
                    .accessibilityValue(L10n.format("%lld item", fallback: "%lld items", viewModel.pendingDeletionIds.count))
                }
            }
        }
        .sheet(isPresented: $showSwipeGuide, onDismiss: {
            guideVisible = false
            handleReviewRequest()
        }) {
            SwipeGuideView()
                .onAppear { guideVisible = true }
        }
        .sheet(isPresented: $viewModel.showAlbumPicker, onDismiss: {
            viewModel.cancelPendingKeep()
            albumSheetVisible = false
            handleReviewRequest()
        }) {
            AlbumPickerSheet(
                photoService: viewModel.photoService,
                assetId: viewModel.pendingKeepAsset?.id,
                onAlbumSelected: { albumId in
                    await viewModel.addToAlbum(albumId: albumId)
                },
                onSkip: {
                    viewModel.skipKeep()
                }
            )
            .presentationDetents([.medium, .large])
            .onAppear { albumSheetVisible = true }
        }
        .navigationDestination(isPresented: $viewModel.showCompletion) {
            SessionCompletionView(viewModel: viewModel)
        }
        // Non-modal error surface. The session is a full-screen task flow — a
        // modal here blocks swiping until dismissed, while the banner leaves
        // the deck usable when the failure is non-fatal.
        .safeAreaInset(edge: .top, spacing: 0) {
            if let message = viewModel.errorMessage {
                ToolErrorBanner(
                    // View-model text: already localized where it is built, so the
                    // lookup misses and falls back to the text itself.
                    message: LocalizedStringKey(message),
                    onDismiss: { viewModel.errorMessage = nil }
                )
                .padding(.horizontal, Spacing.lg)
                .padding(.vertical, Spacing.sm)
            }
        }
        .task {
            // Capture the hosting tab before an asynchronous scan can outlive a tab switch.
            // Keep the weak reference through the completion push so external launches
            // still respect pending deletions. A new session replaces it.
            appNavigation.setActiveSwipeSession(viewModel)
            await viewModel.loadAssetsIfNeeded()
            // One-time zoom hint, only when there is actually a card to pinch.
            // An empty deck leaves the flag unset so the hint fires on a
            // later session that has cards.
            if !hasSeenZoomHint, viewModel.hasMoreCards {
                hasSeenZoomHint = true
                flashZoomHint()
            }
        }
        .onChange(of: viewModel.deletionReviewRequested, initial: true) { _, requested in
            // A deep link asked for a new session while this one held uncommitted
            // deletions — push the review instead of tearing down silently (A1).
            if requested { handleReviewRequest() }
        }
        .onChange(of: appNavigation.swipeDismissRequestID) { _, _ in
            // External dismissal (deep link / tab switch): never drop pending
            // deletions silently — route through the completion review first
            // (APP-07).
            showSwipeGuide = false
            if viewModel.needsDeletionDecision {
                viewModel.requestDeletionReview()
            } else {
                Task { await viewModel.stopAllCaching() }
                dismiss()
            }
        }
        .onChange(of: viewModel.needsDeletionDecision) { _, _ in
            // Committed, discarded or kept for later: a navigation request
            // parked behind those ids can now be applied without losing anything.
            appNavigation.applyDeferredLinkIfPossible()
        }
        .onDisappear {
            viewModel.cancelLoading()
            // Any path that leaves the session view (back, empty-state exit,
            // external dismissal, completion push) releases the prefetch cache
            // so a session never pins images in the image manager (SWIPE-01).
            Task { await viewModel.stopAllCaching() }
            appNavigation.applyDeferredLinkIfPossible()
        }
    }

    private func handleReviewRequest() {
        guard viewModel.deletionReviewRequested else { return }
        // Keep the request parked until UIKit can push the completion screen.
        if showSwipeGuide || guideVisible {
            showSwipeGuide = false
            return
        }
        // Let an album choice or an in-flight add finish. The picker's
        // dismissal callback retries the parked review after cancelling or
        // applying that choice, when the navigation stack is available again.
        guard !viewModel.showAlbumPicker, !albumSheetVisible else { return }
        // Keep repeated requests coalesced while endSession releases its cache.
        Task { @MainActor in
            guard viewModel.deletionReviewRequested else { return }
            if !viewModel.showCompletion { await viewModel.endSession() }
            viewModel.clearDeletionReviewRequest()
        }
    }

    // MARK: - Progress Bar

    private var progressBar: some View {
        GeometryReader { geometry in
            let progress = viewModel.assets.isEmpty ? 0 : CGFloat(viewModel.currentIndex) / CGFloat(viewModel.assets.count)
            ZStack(alignment: .leading) {
                Rectangle()
                    .fill(Color(.systemGray5))
                Rectangle()
                    .fill(.blue)
                    .frame(width: geometry.size.width * progress)
            }
        }
        .frame(height: 3)
        .modifier(SwipeProgressAnimation(index: viewModel.currentIndex, reduceMotion: reduceMotion))
        .accessibilityElement()
        .accessibilityLabel("Review progress")
        .accessibilityValue("\(min(viewModel.currentIndex, viewModel.assets.count)) of \(viewModel.assets.count) reviewed")
    }

    // MARK: - Empty State

    private var emptyState: some View {
        VStack(spacing: Spacing.xl) {
            if viewModel.shouldOfferMarkedReview(hasAccess: viewModel.isPhotoLibraryAccessible) {
                // A resumed deck can have no cards left but still need a decision.
                // Do not suggest starting over before surfacing its saved marks.
                Image(systemName: "trash")
                    .scaledGlyph(ScaledSize.stateGlyph)
                    .foregroundStyle(Color.destructiveText)
                Text(L10n.format("%lld item marked for deletion", fallback: "%lld items marked for deletion",
                                 viewModel.pendingDeletionIds.count))
                    .font(.title2.bold())
                    .multilineTextAlignment(.center)
                Button {
                    Task { await viewModel.endSession() }
                } label: {
                    PrimaryActionLabel(title: "Review Marked Items")
                }
                .disabled(viewModel.isDeletingBatch)
                .scaleOnPress()
                if viewModel.canStartOver { startOverButton }
                undoButton
            } else if viewModel.allPhotosAlreadySwiped {
                Image(systemName: "checkmark.seal")
                    .scaledGlyph(ScaledSize.stateGlyph)
                    .foregroundStyle(.green)

                Text("All Photos Reviewed!")
                    .font(.title2.bold())
                    .multilineTextAlignment(.center)
                    .minimumScaleFactor(0.75)
                Text("You've already swiped through all your photos. Try \"All Media\" to review again, or reset swipe sessions in Settings.")
                    .font(.body)
                    .foregroundStyle(.secondary)
                    .multilineTextAlignment(.center)
                    .padding(.horizontal, Spacing.xxl)

                Button {
                    dismiss()
                } label: {
                    emptyStateButtonLabel("Try Another Filter")
                }
                .scaleOnPress()
            } else if !viewModel.isPhotoLibraryAccessible {
                // A permission problem reads as an empty library; surface it
                // instead of "All Caught Up!" (SWIPE-09). Copy and the offered
                // action come from the shared presentation model, so this screen
                // can never disagree with the tab gate about what a state means —
                // in particular `.restricted` offers no button, because Screen
                // Time or device management keeps the Photos switch disabled.
                let presentation = permissionHandler.permissionState.presentation

                Image(systemName: "lock.shield")
                    .scaledGlyph(ScaledSize.stateGlyph)
                    .foregroundStyle(.orange)

                // Keyed rather than resolved: the copy comes from `L10n`, and a
                // resolved `String` would render verbatim without reading the
                // `\.locale` a language switch changes. See `RootView`.
                Text(LocalizedStringKey(presentation.title))
                    .font(.title2.bold())
                    .multilineTextAlignment(.center)
                Text(presentation.message)
                    .font(.body)
                    .foregroundStyle(.secondary)
                    .multilineTextAlignment(.center)
                    .padding(.horizontal, Spacing.xxl)

                switch presentation.action {
                case .requestPermission:
                    Button {
                        showPermissionPrimer = true
                    } label: {
                        emptyStateButtonLabel("Allow Access")
                    }
                    .scaleOnPress()
                case .openSettings:
                    Button {
                        if let settingsURL = URL(string: UIApplication.openSettingsURLString) {
                            UIApplication.shared.open(settingsURL)
                        }
                    } label: {
                        emptyStateButtonLabel("Open Settings")
                    }
                    .scaleOnPress()
                case .none:
                    EmptyView()
                }
            } else if let reason = viewModel.emptyReason {
                // Access is granted but there is nothing to read: limited access
                // with no photos shared, or a device-side permission problem
                // under full access. Both used to land on "All Caught Up!" and
                // read as a broken app (SWIPE-09). The card states the cause and
                // the steps out of it.
                PhotoRecoveryCard(presentation: reason.recovery) { action in
                    switch action {
                    case .retry:
                        Task { await reloadEmptyDeck() }
                    case .addPhotos, .openSettings:
                        PhotoRecoveryPresentation.Action.perform(action)
                    }
                }
            } else if viewModel.canStartOver {
                // A saved deck stays finished until the user starts it over
                // here or resets swipe sessions in Settings.
                Image(systemName: "checkmark.circle")
                    .scaledGlyph(ScaledSize.stateGlyph)
                    .foregroundStyle(.green)

                Text("All Caught Up!")
                    .font(.title2.bold())
                Text("Every photo in this deck has a decision. Start over to review them again.")
                    .font(.body)
                    .foregroundStyle(.secondary)
                    .multilineTextAlignment(.center)
                    .padding(.horizontal, Spacing.xxl)

                startOverButton
                undoButton
            } else {
                Image(systemName: "checkmark.circle")
                    .scaledGlyph(ScaledSize.stateGlyph)
                    .foregroundStyle(.green)

                Text("All Caught Up!")
                    .font(.title2.bold())
                Text("No more photos to review with this filter.")
                    .font(.body)
                    .foregroundStyle(.secondary)
                    .multilineTextAlignment(.center)

                // A failed/empty fetch reads the same as a genuinely empty deck —
                // offer a retry so a transient failure isn't a dead end (SWIPE-09).
                Button {
                    Task { await reloadEmptyDeck() }
                } label: {
                    emptyStateButtonLabel("Try Again")
                }
                .scaleOnPress()
                undoButton
            }
        }
        .padding()
    }

    private var startOverButton: some View {
        Button {
            confirmStartOver = true
        } label: {
            if viewModel.hasPendingDeletions {
                Text("Start Over").font(.headline).frame(minHeight: 44)
            } else {
                emptyStateButtonLabel("Start Over")
            }
        }
        .scaleOnPress()
        .confirmationDialog("Start this deck over?", isPresented: $confirmStartOver, titleVisibility: .visible) {
            Button("Start Over") {
                Task { await viewModel.startOver() }
            }
        } message: {
            Text("Photos you kept, skipped or added to albums here show again. Photos marked for deletion stay marked.")
        }
    }

    /// The deck's button row is gone once the last card is decided, so the
    /// empty state carries Undo for that last swipe.
    @ViewBuilder
    private var undoButton: some View {
        if !viewModel.undoStack.isEmpty {
            Button {
                Task { await viewModel.undo() }
            } label: {
                Label("Undo", systemImage: "arrow.uturn.backward")
                    .font(.subheadline.weight(.semibold))
                    .frame(minHeight: 44)
            }
            .keyboardShortcut("z", modifiers: .command)
            .disabled(viewModel.isDeletingBatch || viewModel.isPerformingMutation)
            .accessibilityHint("Reverts your last swipe")
        }
    }

    /// Re-reads a deck that came back empty for an access reason.
    ///
    /// Shared by the card's "Try Again" button and the two automatic triggers
    /// below, so returning from Settings or widening a limited selection reloads
    /// the deck without the user having to hunt for the button the copy just
    /// told them about.
    private func reloadEmptyDeck() async {
        // Two triggers fire on the same frame when access is fixed (the
        // permission change and the library generation), and `retryLoad()`
        // clears `isLoading`, so without this guard each one started a full
        // load and the second overwrote the first mid-read.
        // An album undo in flight still needs the deck it started on.
        guard !viewModel.isLoading, !viewModel.isPerformingMutation else { return }
        viewModel.retryLoad()
        await viewModel.loadAssetsIfNeeded()
    }

    /// Filled primary button for the empty state, matching the styling of the
    /// other empty-state actions.
    private func emptyStateButtonLabel(_ title: LocalizedStringKey) -> some View {
        PrimaryActionLabel(title: title, fullWidth: false)
    }

    private func flashZoomHint() {
        toast = ToastMessage(text: L10n.string("Pinch or double-tap a photo to inspect it"), systemImage: "magnifyingglass")
    }
}

private struct ReviewReasonTaskID: Hashable {
    let asset: AssetSummary?
    let generation: Int
    let completion: Bool
}

/// Applies the system motion preference to progress on both advance and undo.
struct SwipeProgressAnimation: ViewModifier {
    let index: Int
    let reduceMotion: Bool

    func body(content: Content) -> some View {
        content.animation(.reduceMotionAware(.smooth, reduceMotion: reduceMotion), value: index)
    }
}

extension SwipeSessionViewModel {
    /// Keep access recovery ahead of saved marks, and marks ahead of a
    /// generic "finished" screen when a user reopens a completed deck.
    func shouldOfferMarkedReview(hasAccess: Bool) -> Bool {
        hasAccess && emptyReason == nil && hasPendingDeletions && !hasMoreCards
            && !isLoading && !showCompletion
    }
}
