import SwiftUI

struct SessionCompletionView: View {
    @Bindable var viewModel: SwipeSessionViewModel
    @Environment(AppNavigation.self) private var appNavigation
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    @State private var showCheckmark = false
    /// Where the user wanted to go when they hit an exit button while deletions
    /// were still pending — resolved after the confirmation dialog (SWIPE-02).
    @State private var pendingExit: ExitDestination?
    /// Success is recorded exactly once per session, either on appear (no
    /// batch deletions pending) or after the commit lands — never both.
    @State private var recordedSessionSuccess = false
    @State private var isCelebrating = false
    @State private var showDeletionReview = false
    @State private var deletionReviewAssets: [AssetSummary] = []

    private enum ExitDestination {
        case swipeHome
        case cleanupTools
    }

    private var stats: SessionStats { viewModel.sessionStats }

    var body: some View {
        // The stats + celebration stack can exceed small-device height: the
        // screen scrolls when it must and stays vertically centered when all
        // content fits.
        GeometryReader { proxy in
            ScrollView {
                completionContent
                    .frame(maxWidth: .infinity)
                    .frame(minHeight: proxy.size.height)
            }
        }
        .navigationBarBackButtonHidden()
        .toolbar(.hidden, for: .tabBar)
        .happyPathCelebration(isPresented: $isCelebrating, statLine: celebrationStatLine)
        .task(id: viewModel.pendingDeletionIds) {
            deletionReviewAssets = await viewModel.fetchPendingDeletionAssets()
        }
        .sheet(isPresented: $showDeletionReview) {
            BatchDeletionReviewSheet(
                viewModel: viewModel,
                assets: deletionReviewAssets
            )
        }
    }

    /// The deck ran out with nothing left pending, or the deletions were
    /// committed. Only then is this a finished session worth celebrating.
    /// An early exit, or keeping everything mid-deck, is not.
    private var isFinished: Bool {
        !viewModel.hasPendingDeletions && (viewModel.deletionCommitted || !viewModel.hasMoreCards)
    }

    private var title: String {
        if viewModel.hasPendingDeletions { return L10n.string("Review Changes") }
        return viewModel.hasMoreCards ? L10n.string("Session Ended") : L10n.string("Session Complete")
    }

    private var pendingCount: Int { viewModel.pendingDeletionIds.count }

    static func items(_ count: Int) -> String {
        L10n.format("%lld item", fallback: "%lld items", count)
    }

    private var completionContent: some View {
        VStack(spacing: Spacing.xxl) {
            if isFinished {
                Image(systemName: "checkmark.circle.fill")
                    .scaledGlyph(ScaledSize.celebrationGlyph)
                    .foregroundStyle(Color.success)
                    .scaleEffect(showCheckmark ? 1.0 : 0.8)
                    .animation(.reduceMotionAware(.spring(response: 0.5, dampingFraction: 0.7), reduceMotion: reduceMotion), value: showCheckmark)
                    .accessibilityHidden(true)
            }

            Text(title)
                .font(.largeTitle.bold())
                .multilineTextAlignment(.center)

            // The one decision on this screen comes first, above the stats.
            if viewModel.hasPendingDeletions {
                pendingDeletionBlock
            }

            // Stats card
            VStack(spacing: Spacing.lg) {
                deletionStatRow
                SessionStatRow(icon: "checkmark", color: Color.success, label: "Kept", value: Self.items(stats.keptCount))
                SessionStatRow(icon: "folder", color: .blue, label: "Added to albums", value: Self.items(stats.organizedCount))
                SessionStatRow(icon: "forward.fill", color: .gray, label: "Skipped", value: Self.items(stats.skippedCount))
                if viewModel.deletionCommitted, stats.deletedBytes > 0 {
                    SessionStatRow(icon: "internaldrive", color: Color.success, label: "Moved to Recently Deleted",
                            value: stats.deletedBytes.formattedFileSize)
                }
            }
            .glassCard()
            .padding(.horizontal, Spacing.lg)

            RecentlyDeletedNotice()

            // One primary action; the second exit is a plain text button.
            VStack(spacing: Spacing.md) {
                if viewModel.hasMoreCards {
                    Button {
                        viewModel.showCompletion = false
                    } label: {
                        SecondaryActionLabel(title: "Resume Session", icon: "arrow.uturn.backward")
                    }
                    .scaleOnPress()
                }

                Button {
                    requestExit(.swipeHome)
                } label: {
                    PrimaryActionLabel(title: "Start Another Session", cornerRadius: CornerRadius.large)
                }
                .scaleOnPress()

                Button("Go to Cleanup Tools") {
                    requestExit(.cleanupTools)
                }
                .font(.subheadline.weight(.semibold))
                .frame(minHeight: 44)

                // Only after something was actually deleted: a share that
                // brags about a session that freed nothing reads as spam to
                // both the sharer and the person receiving it. `celebrationStatLine`
                // also covers "reviewed N items", which is the right line for
                // the prompt but the wrong one for a store link.
                if viewModel.deletionCommitted, stats.deletedCount > 0 {
                    ShareLink(item: AppStoreLinks.shareMessage(statLine: celebrationStatLine)) {
                        Label("Share TidyByte", systemImage: "square.and.arrow.up")
                            .font(.subheadline.weight(.semibold))
                            .frame(minHeight: 44)
                    }
                }
            }
            .disabled(viewModel.isDeletingBatch)
            .padding(.horizontal, Spacing.lg)
            .padding(.bottom, Spacing.lg)
        }
        .readableWidth()
        .padding(.top, Spacing.xl)
        .onAppear {
            showCheckmark = true
            if isFinished {
                HapticHelper.notification(.success)
            }
            // Batch mode records later (after commit); immediate-commit mode
            // already has its final counts on appear.
            if !viewModel.hasPendingDeletions {
                recordSessionSuccess()
            }
        }
        .onChange(of: viewModel.deletionCommitted) { _, committed in
            if committed {
                recordSessionSuccess()
            }
        }
        .confirmationDialog(
            L10n.format("%lld item marked for deletion", fallback: "%lld items marked for deletion", pendingCount),
            isPresented: Binding(
                get: { pendingExit != nil },
                set: { if !$0 { pendingExit = nil } }
            ),
            titleVisibility: .visible
        ) {
            Button(L10n.format("Delete %lld item", fallback: "Delete %lld items", pendingCount), role: .destructive) {
                if let destination = pendingExit {
                    commitAndExit(to: destination)
                }
            }
            if viewModel.deckKey != nil {
                // The deck is saved: the marks wait for the next visit.
                Button("Keep for Later") {
                    if let destination = pendingExit {
                        keepForLaterAndExit(to: destination)
                    }
                }
            }
            Button("Keep All Items") {
                if let destination = pendingExit {
                    discardAndExit(to: destination)
                }
            }
            Button("Cancel", role: .cancel) {
                // Keep the user on the review screen so nothing is lost and they
                // aren't dumped out of their pending batch.
                pendingExit = nil
            }
        } message: {
            Text("Deleted items go to Recently Deleted in Photos, where you can restore them for 30 days.")
        }
        // Non-modal error surface. Retry is preserved from the alert it
        // replaces: a failed commit leaves the pending set intact, so
        // re-running the commit is the correct recovery.
        .safeAreaInset(edge: .top, spacing: 0) {
            if let message = viewModel.deletionErrorMessage {
                ToolErrorBanner(
                    // Already localized at the source: the view model builds it
                    // with `L10n.format` and appends the system's
                    // `localizedDescription`. It is final text, so it renders
                    // verbatim: a lookup would miss, and `Text` would apply
                    // Markdown to a file name inside the system's sentence.
                    message: .runtimeText(message),
                    title: .key("Deletion Error"),
                    onRetry: {
                        viewModel.deletionErrorMessage = nil
                        Task { await viewModel.commitDeletions() }
                    },
                    onDismiss: { viewModel.deletionErrorMessage = nil }
                )
                .padding(.horizontal, Spacing.lg)
                .padding(.vertical, Spacing.sm)
            }
        }
    }

    // MARK: - Happy-Path Review Gating

    /// Counts the session as one successful action only when the user actually
    /// did something (deleted, kept, or organized) — a session exited mid-deck
    /// with zero interactions is not a happy path.
    private func recordSessionSuccess() {
        guard !recordedSessionSuccess else { return }
        guard stats.deletedCount > 0 || stats.keptCount > 0 || stats.organizedCount > 0 else { return }
        recordedSessionSuccess = true
        // Ask only on a real finish, never after an early exit. The success
        // haptic already played on appear.
        if isFinished {
            // A previous early exit earned this milestone. `recordSuccess` would
            // count the action again and look for the NEXT milestone, so consume
            // the held one directly. Held in UserDefaults, so a recreated
            // completion view does not drop it. Consumed either way: someone who
            // rated the app since earning it must not be prompted again.
            if AppPreferences.hasPendingReviewMilestone() {
                if HappyPathReporter.consumePendingReviewMilestone(hasRated: AppPreferences.hasRatedApp()) {
                    isCelebrating = true
                }
            } else {
                HappyPathReporter.recordSuccess(presenting: $isCelebrating)
            }
        } else if AppPreferences.recordSuccessfulAction() {
            // The action counts either way, but the milestone it earned cannot
            // be presented mid-exit. Hold it for the next real finish.
            AppPreferences.savePendingReviewMilestone(true)
        }
    }

    private var celebrationStatLine: String? {
        if viewModel.deletionCommitted, stats.deletedCount > 0 {
            return L10n.format(
                "cleared %lld item (%@)",
                fallback: "cleared %lld items (%@)",
                stats.deletedCount,
                stats.deletedBytes.formattedFileSize
            )
        }
        let reviewed = stats.keptCount + stats.organizedCount + stats.skippedCount
        return reviewed > 0
            ? L10n.format("reviewed %lld item", fallback: "reviewed %lld items", reviewed)
            : nil
    }

    // MARK: - Exit Flow (SWIPE-02)

    /// Every exit button routes through here so pending deletions are never
    /// dropped silently: with uncommitted deletions the user gets a
    /// commit/discard/cancel dialog first and stays on the review screen on
    /// cancel.
    private func requestExit(_ destination: ExitDestination) {
        guard viewModel.needsDeletionDecision else {
            performExit(to: destination)
            return
        }
        pendingExit = destination
    }

    private func performExit(to destination: ExitDestination) {
        switch destination {
        case .swipeHome:
            appNavigation.returnToSwipeHome()
        case .cleanupTools:
            appNavigation.showCleanup()
        }
    }

    private func commitAndExit(to destination: ExitDestination) {
        pendingExit = nil
        Task {
            await viewModel.commitDeletions()
            // Only leave once nothing is pending. `deletionCommitted` stays true
            // after an earlier batch, so it cannot tell a failed retry apart.
            guard !viewModel.hasPendingDeletions else { return }
            performExit(to: destination)
        }
    }

    private func keepForLaterAndExit(to destination: ExitDestination) {
        pendingExit = nil
        viewModel.keepMarksForLater()
        performExit(to: destination)
    }

    private func discardAndExit(to destination: ExitDestination) {
        pendingExit = nil
        viewModel.discardPendingDeletions()
        performExit(to: destination)
    }

    // MARK: - Pending Deletions

    private var pendingDeletionBlock: some View {
        VStack(spacing: Spacing.md) {
            Text("\(Self.items(pendingCount)) marked for deletion · \(viewModel.pendingDeletionBytes.formattedFileSize)")
                .font(.subheadline)
                .foregroundStyle(.secondary)
                .multilineTextAlignment(.center)

            if !deletionReviewAssets.isEmpty {
                Button {
                    showDeletionReview = true
                } label: {
                    ScrollView(.horizontal, showsIndicators: false) {
                        HStack(spacing: Spacing.xs) {
                            ForEach(deletionReviewAssets.prefix(10)) { asset in
                                AsyncThumbnailView(
                                    assetId: asset.id,
                                    photoService: viewModel.photoService,
                                    targetSize: CGSize(width: 140, height: 140)
                                )
                                .frame(width: 64, height: 64)
                                .clipped()
                                .clipShape(RoundedRectangle(cornerRadius: CornerRadius.small))
                            }
                        }
                        .padding(.vertical, Spacing.xs)
                    }
                }
                .buttonStyle(.plain)
                .accessibilityLabel("Review Marked Items")

                Button {
                    showDeletionReview = true
                } label: {
                    SecondaryActionLabel(
                        title: "Review Marked Items",
                        icon: "square.grid.2x2",
                        tint: .primary
                    )
                }
                .disabled(viewModel.isDeletingBatch)
                .scaleOnPress()
            }

            Button {
                Task { await viewModel.commitDeletions() }
            } label: {
                HStack {
                    if viewModel.isDeletingBatch {
                        ProgressView()
                            .tint(.white)
                    }
                    Text(L10n.format("Delete %lld item", fallback: "Delete %lld items", pendingCount))
                        .font(.headline)
                }
                .frame(maxWidth: .infinity)
                .padding(Spacing.lg)
                .background(Color.destructiveFill)
                .foregroundStyle(.white)
                .clipShape(RoundedRectangle(cornerRadius: CornerRadius.large))
            }
            .disabled(viewModel.isDeletingBatch)
            .scaleOnPress()

            Button("Keep All Items") {
                viewModel.discardPendingDeletions()
            }
            .font(.subheadline.weight(.semibold))
            .frame(minHeight: 44)
            .disabled(viewModel.isDeletingBatch)

            Text("Deleted items go to Recently Deleted in Photos for 30 days.")
                .font(.caption)
                .foregroundStyle(.secondary)
                .multilineTextAlignment(.center)
        }
        .padding(.horizontal, Spacing.lg)
    }

    // MARK: - Stat Rows

    @ViewBuilder
    private var deletionStatRow: some View {
        if viewModel.hasPendingDeletions {
            SessionStatRow(icon: "trash", color: .orange, label: "Marked for deletion", value: Self.items(pendingCount))
        } else {
            SessionStatRow(icon: "trash", color: Color.destructive, label: "Deleted", value: Self.items(stats.deletedCount))
        }
    }
}

struct SessionStatRow: View {
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    let icon: String
    let color: Color
    // The label is a catalog key; the count or file size is already localized.
    let label: LocalizedStringKey
    let value: String

    var body: some View {
        Group {
            if dynamicTypeSize.isAccessibilitySize {
                // Accessibility sizes: the label and value go full width below
                // the fixed icon, so neither wraps per word.
                VStack(alignment: .leading, spacing: Spacing.xs) {
                    HStack {
                        Image(systemName: icon)
                            .font(.title3)
                            .foregroundStyle(color)
                            .accessibilityHidden(true)
                        Spacer()
                    }
                    Text(label)
                        .font(.body)
                    Text(value)
                        .font(.body.bold())
                        .foregroundStyle(.secondary)
                }
            } else {
                HStack {
                    Image(systemName: icon)
                        .font(.title3)
                        .foregroundStyle(color)
                        .frame(width: 32)
                        .accessibilityHidden(true)

                    Text(label)
                        .font(.body)

                    Spacer()

                    Text(value)
                        .font(.body.bold())
                        .foregroundStyle(.secondary)
                }
            }
        }
    }
}

/// Interactive grid allowing users to inspect thumbnails and uncheck accidental deletions before commit.
private struct BatchDeletionReviewSheet: View {
    @Bindable var viewModel: SwipeSessionViewModel
    let assets: [AssetSummary]

    @Environment(\.dismiss) private var dismiss
    @State private var markedForDeletion: Set<String>
    @State private var previewAsset: AssetSummary?

    init(viewModel: SwipeSessionViewModel, assets: [AssetSummary]) {
        self.viewModel = viewModel
        self.assets = assets
        _markedForDeletion = State(initialValue: Set(viewModel.pendingDeletionIds))
    }

    private var selectedBytes: Int64 {
        assets.reduce(0) { sum, asset in
            markedForDeletion.contains(asset.id) ? sum + asset.fileSize : sum
        }
    }

    private var keptCount: Int {
        max(0, assets.count - markedForDeletion.count)
    }

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: Spacing.md) {
                    Text(
                        keptCount > 0
                            ? L10n.format("%lld selected · %@", fallback: "%lld selected · %@", markedForDeletion.count, selectedBytes.formattedFileSize)
                            : L10n.format("%lld items · %@", fallback: "%lld items · %@", markedForDeletion.count, selectedBytes.formattedFileSize)
                    )
                    .font(.subheadline)
                    .foregroundStyle(.secondary)
                    .padding(.horizontal, Spacing.lg)

                    LazyVGrid(columns: ResponsiveGrid.photo(), spacing: Spacing.xs) {
                        ForEach(assets) { asset in
                            SelectableMediaGridCell(
                                asset: asset,
                                photoService: viewModel.photoService,
                                isSelected: markedForDeletion.contains(asset.id),
                                bottomBadgeText: asset.mediaType == .video ? "\(asset.formattedDuration) · \(asset.displaySize)" : asset.displaySize,
                                selectionColor: Color.destructiveFill,
                                isSelectionDisabled: viewModel.isDeletingBatch,
                                onPreview: { previewAsset = asset },
                                onToggleSelection: { markedForDeletion.toggle(asset.id) }
                            )
                        }
                    }
                    .padding(.horizontal, Spacing.xs)
                }
                .padding(.vertical, Spacing.sm)
            }
            .safeAreaInset(edge: .bottom) {
                ActionBarView {
                    if markedForDeletion.isEmpty {
                        Button {
                            applySelection()
                            dismiss()
                        } label: {
                            SecondaryActionLabel(title: "Keep All Items")
                        }
                    } else {
                        Text(L10n.format("%lld selected · %@", fallback: "%lld selected · %@", markedForDeletion.count, selectedBytes.formattedFileSize))
                            .font(.subheadline.bold())
                        Spacer()
                        Button("Done") {
                            applySelection()
                            dismiss()
                        }
                        .font(.subheadline.weight(.semibold))
                        Button(role: .destructive) {
                            applySelection()
                            dismiss()
                            Task { await viewModel.commitDeletions() }
                        } label: {
                            Text(L10n.format("Delete %lld item", fallback: "Delete %lld items", markedForDeletion.count))
                                .font(.headline)
                        }
                        .buttonStyle(.borderedProminent)
                        .tint(Color.destructiveFill)
                        .disabled(viewModel.isDeletingBatch)
                    }
                }
            }
            .localizedNavigationTitle("Review Changes")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Cancel") { dismiss() }
                }
                ToolbarItem(placement: .topBarTrailing) {
                    SelectAllToolbarButton(
                        allSelected: markedForDeletion.count == assets.count && !assets.isEmpty,
                        selectAll: { markedForDeletion = Set(assets.map(\.id)) },
                        deselectAll: { markedForDeletion.removeAll() }
                    )
                }
            }
            .fullScreenCover(item: $previewAsset) { asset in
                MediaPreviewView(
                    assets: assets,
                    startIndex: assets.firstIndex { $0.id == asset.id } ?? 0,
                    photoService: viewModel.photoService
                )
            }
            .onAppear {
                markedForDeletion = Set(viewModel.pendingDeletionIds)
            }
        }
    }

    private func applySelection() {
        let allIds = Set(assets.map(\.id))
        let keptIds = allIds.subtracting(markedForDeletion)
        viewModel.applyDeletionReview(keeping: keptIds)
    }
}
