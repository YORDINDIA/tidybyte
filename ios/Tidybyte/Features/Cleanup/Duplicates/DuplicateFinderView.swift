import SwiftUI

struct DuplicateFinderView: View {
    @State private var viewModel = DuplicateFinderViewModel()
    @Environment(LibraryChangeMonitor.self) private var libraryMonitor
    @State private var showDeleteConfirm = false
    // Set by a row's swipe-to-delete so the shared confirmation deletes only
    // that group's checked copies. nil means the bottom bar's selection.
    @State private var pendingGroup: DuplicateGroup?
    @State private var selectedGroup: DuplicateGroup?
    @State private var preview: GroupPreviewContext?
    @State private var isCelebrating = false
    private let photoService = PhotoLibraryService.shared
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    /// How many items the shared confirmation will delete: the swiped group's
    /// checked copies, or the whole bottom-bar selection.
    private var pendingDeleteCount: Int {
        if let pendingGroup { return viewModel.checkedIds(in: pendingGroup).count }
        return viewModel.selectedForDeletion.count
    }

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
                    title: .key("Duplicates"),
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
        // A resolved `String`, not the literal: the literal is the same
        // `LocalizedStringKey` before and after a language switch, so SwiftUI
        // pushes no title update, and a screen that was hidden while the
        // language changed keeps the old title. A `String` differs between the
        // two languages, so the title is re-applied.
        .localizedNavigationTitle("Duplicates")
        .navigationBarTitleDisplayMode(dynamicTypeSize.isAccessibilitySize ? .inline : .automatic)
        .happyPathCelebration(
            isPresented: $isCelebrating,
            statLine: L10n.format("removed %lld duplicate", fallback: "removed %lld duplicates", viewModel.deletedCount)
        )
        .toolbar {
            if viewModel.scanState == .completed && !viewModel.allGroups.isEmpty {
                ToolbarItemGroup(placement: .topBarTrailing) {
                    SortMenu(
                        selection: $viewModel.groupSortOrder,
                        options: GroupSortOrder.allCases,
                        title: \.displayName
                    )
                    // DUP-04c: select/deselect every asset across all groups.
                    // Delete lives in the bottom bar only.
                    SelectAllToolbarButton(
                        allSelected: viewModel.allSelectedForDeletion,
                        selectAll: { viewModel.selectAllForDeletion() },
                        deselectAll: { viewModel.deselectAllForDeletion() }
                    )
                    // DUP-05: a scan type / library change needs a fresh scan — return
                    // to the idle screen instead of being stuck on stale results.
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
                group: DuplicateComparison(group),
                selectedForDeletion: $viewModel.selectedForDeletion,
                onSetBest: { assetId, groupId in
                    viewModel.setBest(assetId: assetId, in: groupId)
                },
                descriptor: .duplicates
            )
            .localizedNavigationTitle("Compare")
            .navigationBarTitleDisplayMode(.inline)
        }
        .alert(CleanupDeletion.confirmTitle(count: pendingDeleteCount), isPresented: $showDeleteConfirm) {
            Button("Cancel", role: .cancel) { }
            Button("Delete", role: .destructive) {
                let group = pendingGroup
                pendingGroup = nil
                Task {
                    if let group {
                        await viewModel.delete(group: group)
                    } else {
                        await viewModel.deleteSelected()
                    }
                    // DUP-04d: only celebrate an actual deletion (the guard can
                    // still return early on an empty selection).
                    if viewModel.errorMessage == nil && viewModel.deletedCount > 0 {
                        HappyPathReporter.fire(isCelebrating: $isCelebrating)
                    }
                }
            }
        } message: {
            Text(CleanupDeletion.confirmMessage(L10n.string("The best copy of each group will be kept.")))
        }
        // Items deleted elsewhere leave their groups when the library changes.
        .task {
            await viewModel.restoreSavedScan()
        }
        .task(id: libraryMonitor.generation) {
            await viewModel.pruneDeleted()
        }
    }

    // MARK: - Idle

    private var idleView: some View {
        ToolIdleView(
            icon: "doc.on.doc",
            tint: .red,
            title: "Find Duplicate Photos",
            message: "Scan your library for exact and visually similar duplicates.",
            primaryTitle: "Start Scan",
            primaryHint: "Scans your whole library for duplicates",
            primaryAction: {
                HapticHelper.impact(.light)
                // DUP-02: route through the VM-held task so the scan is
                // cancellable and re-entry is guarded.
                viewModel.startScan()
            }
        ) {
            VStack(spacing: Spacing.sm) {
                Picker("Scan Type", selection: $viewModel.scanType) {
                    ForEach(DuplicateScanType.allCases, id: \.self) { Text($0.displayName).tag($0) }
                }
                .pickerStyle(.segmented)

                Text(viewModel.scanType.description)
                    .font(.caption)
                    .foregroundStyle(.secondary)
                    .multilineTextAlignment(.center)
                    .fixedSize(horizontal: false, vertical: true)
            }
        }
        .fadeSlideIn()
    }

    // MARK: - Scanning

    private func scanningView(progress: Float) -> some View {
        ToolScanningView(
            icon: "magnifyingglass",
            tint: CleanupTool.duplicates.color,
            title: "Scanning for duplicates...",
            progress: progress,
            onCancel: {
                HapticHelper.impact(.light)
                viewModel.cancelScan()
            },
            onStartOver: {
                SavedScanStore.removeCheckpoint(name: DuplicateFinderViewModel.savedName)
                viewModel.cancelScan(persistCheckpoint: false)
            },
            isPaused: viewModel.isScanPaused,
            onTogglePause: { viewModel.toggleScanPause() }
        )
        .fadeSlideIn()
    }

    // MARK: - Live results

    /// The groups found so far, with the scan's status above them. Read-only:
    /// the list is still growing, so selecting, keeping and deleting wait for
    /// the end. Rows have no selection, no Compare and no swipe actions, and a
    /// preview opened from one is a snapshot of that group with no delete.
    private func liveResultsView(progress: Float) -> some View {
        VStack(spacing: 0) {
            ToolScanningBanner(
                tint: CleanupTool.duplicates.color,
                progress: progress,
                detail: L10n.format("%lld group", fallback: "%lld groups", viewModel.liveGroups.count),
                isPaused: viewModel.isScanPaused,
                onTogglePause: { viewModel.toggleScanPause() },
                onCancel: {
                    HapticHelper.impact(.light)
                    viewModel.cancelScan()
                },
                onStartOver: {
                    SavedScanStore.removeCheckpoint(name: DuplicateFinderViewModel.savedName)
                    viewModel.cancelScan(persistCheckpoint: false)
                }
            )

            List {
                ForEach(viewModel.liveGroups) { group in
                    duplicateGroupRow(group, readOnly: true)
                }
            }
            .listStyle(.plain)
        }
    }

    // MARK: - Results

    private var resultsView: some View {
        VStack(spacing: 0) {
            LimitedLibraryBanner()
                .padding(.horizontal, Spacing.lg)
                .padding(.top, Spacing.sm)

            Group {
            if viewModel.allGroups.isEmpty {
                EmptyStateView(icon: "checkmark.circle", title: "No Duplicates Found", message: "Your photo library is clean!", iconColor: .green, actionTitle: "Scan Again") {
                    viewModel.scanState = .idle
                }
            } else {
                VStack(spacing: 0) {
                    VStack(alignment: .leading, spacing: Spacing.xs) {
                        CleanupSummaryCard(
                            icon: CleanupTool.duplicates.icon,
                            tint: CleanupTool.duplicates.color,
                            headline: Text(L10n.format("%lld group", fallback: "%lld groups", viewModel.allGroups.count)),
                            subtitle: Text("\(viewModel.totalDuplicateCount) duplicates · \(viewModel.selectedSavingsBytes.formattedFileSize) selected")
                        )
                        if let date = viewModel.savedScanDate {
                            SavedScanNote(date: date, inset: Spacing.xs)
                        }
                        if viewModel.skippedICloudCount > 0 {
                            Text(L10n.format("%lld iCloud-only photo skipped (not on this device)",
                                             fallback: "%lld iCloud-only photos skipped (not on this device)",
                                             viewModel.skippedICloudCount))
                                .font(.caption2)
                                .foregroundStyle(.secondary)
                                .padding(.horizontal, Spacing.xs)
                        }
                        // Only while no visual group has a pick yet.
                        if viewModel.allGroups.contains(where: { $0.type == .visual }),
                           !viewModel.allGroups.contains(where: { $0.type == .visual && !viewModel.checkedIds(in: $0).isEmpty }) {
                            Text("Visual matches are not selected. Open a group to pick, or tap Select All.")
                                .font(.caption2)
                                .foregroundStyle(.secondary)
                                .padding(.horizontal, Spacing.xs)
                        }
                    }
                    .padding(.horizontal, Spacing.lg)
                    .padding(.vertical, Spacing.sm)
                    .fadeSlideIn()

                    List {
                        ForEach(Array(viewModel.sortedGroups.enumerated()), id: \.element.id) { index, group in
                            duplicateGroupRow(group)
                            // DUP-04a: delete just this group's checked assets. No
                            // full swipe: a delete needs a deliberate tap.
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
                                }
                            }
                            .fadeSlideIn(delay: Double(index) * 0.03)
                        }
                    }
                    .listStyle(.plain)

                    // DUP-04b: delete-selected bar, mirroring Similar Photos.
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
                                    pendingGroup = nil
                                    showDeleteConfirm = true
                                } label: {
                                    Text(dynamicTypeSize.isAccessibilitySize ? "Delete" : "Delete Selected (\(viewModel.selectedForDeletion.count))")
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

    /// Accessibility sizes need room for "Keep as Best" and the star label; the
    /// thumbnails stay 96 pt, centered in a wider column.
    private var groupColumnWidth: CGFloat { dynamicTypeSize.isAccessibilitySize ? 150 : 96 }

    /// `readOnly` is the live list shown while the scan runs: the keeper stays
    /// marked, and the controls that select or change anything are left out.
    private func duplicateGroupRow(_ group: DuplicateGroup, readOnly: Bool = false) -> some View {
        VStack(alignment: .leading, spacing: Spacing.sm) {
            // The header's Select marks the whole group and Compare opens the
            // comparison; each thumbnail opens a preview; the circle marks
            // one photo for deletion. Same pattern as Similar and Bursts.
            AdaptiveRow(spacing: nil) {
                // Two whole phrases, one per group type, rather than a noun
                // spliced into a shared template: "%lld %@" cannot be
                // reordered into languages that put the number after the
                // noun, and the two forms pluralize independently.
                Text(group.type == .exact
                     ? L10n.format("%lld exact copies", group.assets.count)
                     : L10n.format("%lld look-alike photos", group.assets.count))
                    .font(.subheadline.bold())
                if !readOnly {
                    AdaptiveSpacer()
                    GroupSelectToggle(isMarked: viewModel.isGroupSelected(group)) {
                        viewModel.toggleGroupSelection(group)
                    }
                    // Keeps "Select" and "Compare" apart, so they read as two controls.
                    .padding(.trailing, Spacing.md)
                    Button { selectedGroup = group } label: {
                        HStack(spacing: Spacing.xs) {
                            Text("Compare")
                                .font(.caption.bold())
                            Image(systemName: "chevron.forward")
                                .font(.caption)
                                .foregroundStyle(.tertiary)
                        }
                        .frame(minHeight: 44)
                        .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                    .accessibilityHint("Opens the side-by-side comparison")
                }
            }

            ScrollView(.horizontal, showsIndicators: false) {
                HStack(alignment: .top, spacing: Spacing.sm) {
                    ForEach(Array(group.assets.enumerated()), id: \.element.id) { index, asset in
                        let isKeeper = asset.id == group.bestAssetId
                        let isKept = !viewModel.selectedForDeletion.contains(asset.id)
                        VStack(spacing: Spacing.xs) {
                            AsyncThumbnailView(assetId: asset.id, modificationDate: asset.modificationDate, photoService: photoService)
                                .frame(width: 96, height: 96)
                                .clipShape(RoundedRectangle(cornerRadius: CornerRadius.small))
                                .overlay(
                                    RoundedRectangle(cornerRadius: CornerRadius.small)
                                        .stroke(isKeeper ? Color.success : Color.clear, lineWidth: 2)
                                )
                                .overlay(alignment: .bottomLeading) {
                                    if asset.isFavorite {
                                        FavoriteMark().padding(Spacing.xs)
                                    }
                                }
                                .contentShape(Rectangle())
                                .onTapGesture {
                                    preview = GroupPreviewContext(assets: group.assets, startIndex: index)
                                }
                                .accessibilityAddTraits(.isButton)
                                .accessibilityLabel("Preview photo, \(asset.displaySize)")
                                .overlay(alignment: .topTrailing) {
                                    if !isKeeper && !readOnly {
                                        DeleteToggle(isMarked: viewModel.selectedForDeletion.contains(asset.id)) {
                                            viewModel.toggleSelection(asset.id)
                                        }
                                        .offset(x: Spacing.xs, y: -Spacing.xs)
                                    }
                                }

                            if isKeeper {
                                KeeperMark()
                                    .frame(minHeight: 44)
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

            Text(group.assets.map(\.displaySize).joined(separator: " · "))
                .font(.caption2)
                .foregroundStyle(.secondary)
        }
        .padding(.vertical, Spacing.xs)
    }
}
