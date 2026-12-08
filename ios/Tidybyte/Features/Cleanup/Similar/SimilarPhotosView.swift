import SwiftUI

struct SimilarPhotosView: View {
    @State private var viewModel = SimilarPhotosViewModel()
    @Environment(LibraryChangeMonitor.self) private var libraryMonitor
    @State private var showDeleteConfirm = false
    @State private var pendingGroup: SimilarGroup?
    @State private var selectedGroup: SimilarGroup?
    @State private var preview: GroupPreviewContext?
    @State private var isCelebrating = false

    private var pendingDeleteCount: Int {
        if let pendingGroup { return viewModel.checkedIds(in: pendingGroup).count }
        return viewModel.selectedForDeletion.count
    }
    // Shared with the Settings mirror on the same key — @AppStorage is the single
    // source of truth, so a change in either screen is observed by the other (the
    // value is invisible to @Observable if held on the VM, hence it lives here).
    @AppStorage(AppPreferences.Key.similarPhotoTimeWindow) private var timeWindow: Double = AppPreferences.Default.similarPhotoTimeWindow
    private let photoService = PhotoLibraryService.shared
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    var body: some View {
        VStack(spacing: 0) {
            // Non-modal error surface. Replaces the OK-only alert: an alert
            // interrupts the task and costs a tap to dismiss, and it left the
            // screen exactly as it already was.
            if let message = viewModel.errorMessage {
                ToolErrorBanner(
                    // Runtime text, so it renders verbatim: the view model
                    // fills this with `error.localizedDescription` or with a
                    // sentence it built through `L10n`, and both are already in
                    // the user's language. Looking it up as a key would miss,
                    // and `Text` would apply Markdown to it.
                    message: .runtimeText(message),
                    title: .runtimeText(CleanupTool.similar.name),
                    onDismiss: { viewModel.errorMessage = nil }
                )
                .padding(.horizontal, Spacing.lg)
                .padding(.top, Spacing.sm)
            }

            Group {
                switch viewModel.scanState {
                case .idle:
                    idleView
                        .transition(.stateTransition)
                case .scanning(let progress):
                    if viewModel.liveGroups.isEmpty {
                        scanningView(progress: progress)
                            .transition(.stateTransition)
                    } else {
                        liveResultsView(progress: progress)
                    }
                case .completed:
                    resultsView
                        .transition(.stateTransition)
                }
            }
        }
        .animation(.reduceMotionAware(.spring(response: 0.4, dampingFraction: 0.85), reduceMotion: reduceMotion), value: viewModel.scanState)
        .localizedNavigationTitle("Similar Photos")
        .navigationBarTitleDisplayMode(dynamicTypeSize.isAccessibilitySize ? .inline : .automatic)
        .happyPathCelebration(
            isPresented: $isCelebrating,
            statLine: L10n.format(
                "removed %lld similar photo",
                fallback: "removed %lld similar photos",
                viewModel.deletedCount
            )
        )
        .toolbar {
            if viewModel.scanState == .completed && !viewModel.groups.isEmpty {
                ToolbarItemGroup(placement: .topBarTrailing) {
                    SortMenu(
                        selection: $viewModel.groupSortOrder,
                        options: GroupSortOrder.allCases,
                        title: \.displayName
                    )
                    // Delete lives in the bottom bar only. Select All applies the
                    // suggestion: every non-keeper except favorites.
                    if viewModel.hasSuggestions {
                        SelectAllToolbarButton(
                            allSelected: viewModel.allSuggestedSelected,
                            selectAll: { viewModel.selectSuggested() },
                            deselectAll: { viewModel.deselectAll() }
                        )
                    }
                    // Back to the idle screen, where the time-window slider lives —
                    // otherwise there's no way to change the window once results show.
                    Button {
                        HapticHelper.impact(.light)
                        viewModel.scanState = .idle
                    } label: {
                        Image(systemName: "arrow.counterclockwise")
                    }
                    .accessibilityLabel("New Scan")
                }
            }
        }
        .fullScreenCover(item: $preview) { context in
            MediaPreviewView(assets: context.assets, startIndex: context.startIndex, photoService: photoService)
        }
        .navigationDestination(item: $selectedGroup) { group in
            GroupComparisonView(
                group: SimilarComparison(group),
                selectedForDeletion: $viewModel.selectedForDeletion,
                onSetBest: { assetId, groupId in
                    viewModel.setBest(assetId: assetId, in: groupId)
                },
                descriptor: .similar,
                extraDetail: { asset in
                    if let quality = group.qualityScores[asset.id] {
                        ComparisonQualitySection(quality: quality)
                    }
                }
            )
            .localizedNavigationTitle("Review Group")
            .navigationBarTitleDisplayMode(.inline)
        }
        .alert(CleanupDeletion.confirmTitle(count: pendingDeleteCount), isPresented: $showDeleteConfirm) {
            Button("Cancel", role: .cancel) { pendingGroup = nil }
            Button("Delete", role: .destructive) {
                let group = pendingGroup
                pendingGroup = nil
                Task {
                    if let group {
                        await viewModel.delete(group: group)
                    } else {
                        await viewModel.deleteSelected()
                    }
                    // DUP-04d: only celebrate an actual deletion.
                    if viewModel.errorMessage == nil && viewModel.deletedCount > 0 {
                        HappyPathReporter.fire(isCelebrating: $isCelebrating)
                    }
                }
            }
        } message: {
            Text(CleanupDeletion.confirmMessage(L10n.string("The best photo from each group will be kept.")))
        }
        // DUP-02: leaving the screen must stop the scan.
        // Items deleted elsewhere leave their groups when the library changes.
        .task {
            await viewModel.restoreSavedScan(timeWindow: timeWindow)
        }
        .task(id: libraryMonitor.generation) {
            await viewModel.pruneDeleted()
        }
    }

    // MARK: - Idle View

    private var idleView: some View {
        ToolIdleView(
            icon: "square.on.square",
            tint: CleanupTool.similar.color,
            title: "Find Similar Photos",
            message: "Groups photos taken within \(Int(timeWindow)) seconds of each other.",
            primaryTitle: "Start Scan",
            primaryHint: "Scans your library for photos taken close together",
            primaryAction: {
                HapticHelper.impact(.light)
                // DUP-02: route through the VM-held task so the scan is
                // cancellable and re-entry is guarded.
                viewModel.startScan(timeWindow: timeWindow)
            }
        ) {
            VStack(spacing: Spacing.sm) {
                Text("Time Window: \(Int(timeWindow))s")
                    .font(.caption.bold())
                    .foregroundStyle(.secondary)

                Slider(value: $timeWindow, in: 1...60, step: 1)
                    .onChange(of: timeWindow) {
                        HapticHelper.selection()
                    }
            }
            .glassCard()
        }
        .fadeSlideIn()
    }

    // MARK: - Scanning View

    private func scanningView(progress: Float) -> some View {
        ToolScanningView(
            icon: "magnifyingglass",
            tint: CleanupTool.similar.color,
            title: "Grouping similar photos...",
            progress: progress,
            onCancel: {
                HapticHelper.impact(.light)
                viewModel.cancelScan()
            },
            onStartOver: {
                SavedScanStore.removeCheckpoint(name: SimilarPhotosViewModel.savedName)
                viewModel.cancelScan(persistCheckpoint: false)
            },
            isPaused: viewModel.isScanPaused,
            onTogglePause: { viewModel.toggleScanPause() }
        )
        .fadeSlideIn()
    }

    // MARK: - Live Results View

    /// The groups found so far, with the scan's status above them. Read-only:
    /// the list is still growing and a library change may yet discard it, so
    /// selecting, keeping and deleting wait for the end. A group whose photo was
    /// deleted meanwhile still shows; its thumbnail falls back to the placeholder.
    private func liveResultsView(progress: Float) -> some View {
        VStack(spacing: 0) {
            ToolScanningBanner(
                tint: CleanupTool.similar.color,
                progress: progress,
                detail: L10n.format(
                    "%lld group found",
                    fallback: "%lld groups found",
                    viewModel.liveGroups.count
                ),
                isPaused: viewModel.isScanPaused,
                onTogglePause: { viewModel.toggleScanPause() },
                onCancel: {
                    HapticHelper.impact(.light)
                    viewModel.cancelScan()
                }
            )

            // The full-screen status offers Start Over; keep it reachable here.
            Button(role: .destructive) {
                SavedScanStore.removeCheckpoint(name: SimilarPhotosViewModel.savedName)
                viewModel.cancelScan(persistCheckpoint: false)
            } label: {
                Text("Start Over")
                    .font(.caption.weight(.semibold))
            }
            .buttonStyle(.bordered)
            .frame(maxWidth: .infinity, alignment: .trailing)
            .padding(.horizontal, Spacing.lg)
            .padding(.vertical, Spacing.xs)

            // Scan order, oldest first, so new groups arrive at the bottom and
            // nothing moves under the user's finger.
            List {
                ForEach(viewModel.liveGroups) { group in
                    groupRow(group, readOnly: true)
                }
            }
            .listStyle(.plain)
        }
    }

    // MARK: - Results View

    private var resultsView: some View {
        VStack(spacing: 0) {
            LimitedLibraryBanner()
                .padding(.horizontal, Spacing.lg)
                .padding(.top, Spacing.sm)

            Group {
            if viewModel.groups.isEmpty {
                EmptyStateView(
                    icon: "checkmark.circle",
                    title: "No Similar Photos Found",
                    message: "Your library looks clean!",
                    iconColor: .green,
                    actionTitle: "Scan Again"
                ) {
                    HapticHelper.impact(.light)
                    viewModel.scanState = .idle
                }
            } else {
                VStack(spacing: 0) {
                    List {
                        // Summary card
                        Section {
                            VStack(alignment: .leading, spacing: Spacing.xs) {
                                CleanupSummaryCard(
                                    icon: CleanupTool.similar.icon,
                                    tint: CleanupTool.similar.color,
                                    headline: Text(L10n.format("%lld group found", fallback: "%lld groups found", viewModel.groups.count)),
                                    subtitle: Text("\(viewModel.totalDuplicateCount) extras · \(viewModel.selectedSavingsBytes.formattedFileSize) selected")
                                )
                                if viewModel.selectedForDeletion.isEmpty {
                                    Text(viewModel.hasSuggestions ? "Nothing is selected. Tap the circles to pick, or tap Select All." : "Nothing is selected. Tap the circles to pick.")
                                        .font(.caption2)
                                        .foregroundStyle(.secondary)
                                        .padding(.horizontal, Spacing.xs)
                                }
                                if let date = viewModel.savedScanDate {
                                    SavedScanNote(date: date, inset: Spacing.xs)
                                }
                            }
                            .listRowInsets(EdgeInsets(top: Spacing.sm, leading: Spacing.lg, bottom: Spacing.sm, trailing: Spacing.lg))
                            .listRowSeparator(.hidden)
                            .listRowBackground(Color.clear)
                        }
                        .fadeSlideIn()

                        // Groups
                        ForEach(Array(viewModel.sortedGroups.enumerated()), id: \.element.id) { index, group in
                            groupRow(group)
                                .swipeActions(edge: .trailing, allowsFullSwipe: false) {
                                    let checked = viewModel.checkedIds(in: group).count
                                    if checked > 0 {
                                        Button(role: .destructive) {
                                            HapticHelper.impact(.light)
                                            pendingGroup = group
                                            showDeleteConfirm = true
                                        } label: {
                                            Label("Delete \(checked)", systemImage: "trash")
                                        }
                                        .disabled(viewModel.isDeleting)
                                    }
                                }
                                .fadeSlideIn(delay: Double(index) * 0.03)
                        }
                    }
                    .listStyle(.plain)

                    // Bottom action bar
                    if !viewModel.selectedForDeletion.isEmpty {
                        CleanupActionBar {
                            if dynamicTypeSize.isAccessibilitySize {
                                Text("\(viewModel.selectedForDeletion.count) selected · \(viewModel.selectedSavingsBytes.formattedFileSize)")
                                    .font(.caption.bold())
                            } else {
                                VStack(alignment: .leading, spacing: Spacing.xs) {
                                    Text("\(viewModel.selectedForDeletion.count) selected")
                                        .font(.caption.bold())
                                    Text(viewModel.selectedSavingsBytes.formattedFileSize)
                                        .font(.caption)
                                        .foregroundStyle(.secondary)
                                }
                            }

                            AdaptiveSpacer()

                            if viewModel.isDeleting {
                                // DUP-09: in-flight feedback instead of a dead button.
                                ProgressView()
                                    .padding(.horizontal, Spacing.xxl)
                                    .padding(.vertical, Spacing.sm)
                            } else {
                                Button {
                                    HapticHelper.impact(.light)
                                    showDeleteConfirm = true
                                } label: {
                                    Text(dynamicTypeSize.isAccessibilitySize ? "Delete" : "Delete Selected")
                                        .font(.headline)
                                        .fixedSize(horizontal: false, vertical: true)
                                        .padding(.horizontal, Spacing.xxl)
                                        .padding(.vertical, Spacing.sm)
                                        .frame(maxWidth: dynamicTypeSize.isAccessibilitySize ? .infinity : nil)
                                        .background(Color.destructive)
                                        .foregroundStyle(.white)
                                        .clipShape(RoundedRectangle(cornerRadius: CornerRadius.medium))
                                }
                                .scaleOnPress()
                            }
                        }
                    }
                }
            }
            }
        }
    }

    // MARK: - Group Row

    /// Accessibility sizes need room for "Keep as Best" and the star label; the
    /// thumbnails stay 96 pt, centered in a wider column.
    private var groupColumnWidth: CGFloat { dynamicTypeSize.isAccessibilitySize ? 150 : 96 }

    /// `readOnly` is the scan-time row: the photos open in the preview, but there
    /// is no Select, Review, delete mark or keeper change while the scan runs.
    private func groupRow(_ group: SimilarGroup, readOnly: Bool = false) -> some View {
        VStack(alignment: .leading, spacing: Spacing.sm) {
            // Select marks the whole group; Review opens the comparison.
            AdaptiveRow(spacing: nil) {
                Text("\(group.assets.count) photos")
                    .font(.subheadline.bold())
                AdaptiveSpacer()
                if let date = group.assets.first?.creationDate {
                    Text(date, format: .dateTime.day().month(.abbreviated).year())
                        .font(.caption)
                        .foregroundStyle(.secondary)
                }
                if !readOnly {
                    GroupSelectToggle(isMarked: viewModel.isGroupSelected(group)) {
                        viewModel.toggleGroupSelection(group)
                    }
                    .disabled(viewModel.isDeleting)
                    // Keeps "Select" and "Review" apart, so they read as two controls.
                    .padding(.trailing, Spacing.md)
                    SimilarGroupReviewButton(count: group.assets.count, date: group.assets.first?.creationDate) {
                        selectedGroup = group
                    }
                }
            }

            ScrollView(.horizontal, showsIndicators: false) {
                // Top-aligned when read-only: the non-keepers have no controls
                // under them, so centering would lift them off the keeper's row.
                HStack(alignment: readOnly ? VerticalAlignment.top : VerticalAlignment.center, spacing: Spacing.sm) {
                    ForEach(Array(group.assets.enumerated()), id: \.element.id) { index, asset in
                        let quality = group.qualityScores[asset.id]
                        let isKeeper = asset.id == group.bestAssetId
                        let isKept = !viewModel.selectedForDeletion.contains(asset.id)
                        VStack(spacing: Spacing.xs) {
                            AsyncThumbnailView(assetId: asset.id, photoService: photoService)
                                .frame(width: 96, height: 96)
                                .clipShape(RoundedRectangle(cornerRadius: CornerRadius.small))
                                .overlay(
                                    RoundedRectangle(cornerRadius: CornerRadius.small)
                                        .stroke(isKeeper ? Color.success : Color.clear, lineWidth: 2)
                                )
                                .overlay(alignment: .bottom) {
                                    if let quality {
                                        sharpnessBar(quality.sharpness)
                                            .padding(.horizontal, Spacing.xs)
                                            .padding(.bottom, Spacing.xs)
                                            .accessibilityLabel("Sharpness \(Int((quality.sharpness * 100).rounded())) percent")
                                    }
                                }
                                .overlay(alignment: .bottomTrailing) {
                                    // Above the sharpness bar.
                                    if asset.isFavorite {
                                        FavoriteMark()
                                            .padding(.trailing, Spacing.xs)
                                            .padding(.bottom, Spacing.md)
                                    }
                                }
                                .overlay(alignment: .topLeading) {
                                    HStack(spacing: 2) {
                                        if let icon = exposureIcon(quality) {
                                            Image(systemName: icon)
                                                .accessibilityLabel(icon == "sun.max.fill" ? "Too bright" : "Too dark")
                                        }
                                        // C10: quality was scored from a low-res
                                        // iCloud copy.
                                        if quality?.usedFallback == true {
                                            Image(systemName: "icloud.and.arrow.down")
                                                .accessibilityLabel("Quality analyzed from a low-resolution copy")
                                        }
                                    }
                                    .font(.caption2.bold())
                                    .foregroundStyle(.white)
                                    .shadow(color: .black.opacity(0.6), radius: 1, x: 0, y: 1)
                                    .padding(Spacing.xs)
                                }
                                .contentShape(Rectangle())
                                .onTapGesture {
                                    preview = GroupPreviewContext(assets: group.assets, startIndex: index)
                                }
                                .accessibilityLabel(isKeeper ? "Preview photo, recommended to keep" : "Preview photo")
                                .accessibilityAddTraits(.isButton)
                                .overlay(alignment: .topTrailing) {
                                    if !isKeeper && !readOnly {
                                        DeleteToggle(isMarked: viewModel.selectedForDeletion.contains(asset.id)) {
                                            viewModel.toggleSelection(asset.id)
                                        }
                                        .disabled(viewModel.isDeleting)
                                        .offset(x: Spacing.xs, y: -Spacing.xs)
                                    }
                                }

                            if isKeeper {
                                KeeperMark(reason: group.bestReason.displayName)
                                    .frame(minHeight: 44)
                                    .accessibilityLabel("Recommended to keep: \(group.bestReason.displayName)")
                            } else if !readOnly {
                                VStack(spacing: 0) {
                                    if isKept {
                                        KeptMark()
                                            .frame(minHeight: 24)
                                    }
                                    MakeKeeperButton {
                                        viewModel.setBest(assetId: asset.id, in: group.id)
                                    }
                                }
                            }
                        }
                        .frame(width: groupColumnWidth)
                    }
                }
            }
        }
        .padding(.vertical, Spacing.xs)
    }

    // MARK: - Quality chips

    private func sharpnessBar(_ value: Float) -> some View {
        ZStack(alignment: .leading) {
            Capsule().fill(Color.black.opacity(0.35))
            Capsule()
                .fill(sharpnessColor(value))
                .frame(width: max(3, 64 * CGFloat(min(1, max(0, value)))))
        }
        .frame(width: 64, height: 4)
    }

    private func sharpnessColor(_ value: Float) -> Color {
        if value >= 0.6 { return .success }
        if value >= 0.4 { return .warning }
        return .destructive
    }

    /// Returns an SF Symbol only when the photo is flagged dark/bright — nothing
    /// for well-exposed photos, so the common case stays uncluttered.
    private func exposureIcon(_ quality: AssetQuality?) -> String? {
        guard let quality else { return nil }
        if quality.isTooDark { return "moon.fill" }
        if quality.isOverexposed { return "sun.max.fill" }
        return nil
    }
}

struct SimilarGroupReviewButton: View {
    let count: Int
    let date: Date?
    let review: () -> Void

    static func reviewLabel(count: Int, date: Date?) -> String {
        let parts = [L10n.string("Review"), L10n.format("%lld photos", count), date.map { Formatters.mediumDate($0) }]
        return parts.compactMap { $0 }.joined(separator: ", ")
    }

    var body: some View {
        Button(action: review) {
            HStack(spacing: Spacing.xs) {
                Text("Review").font(.caption.bold())
                Image(systemName: "chevron.forward").font(.caption).foregroundStyle(.tertiary)
            }
            .frame(minHeight: 44)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityLabel(Text(verbatim: Self.reviewLabel(count: count, date: date)))
    }
}
