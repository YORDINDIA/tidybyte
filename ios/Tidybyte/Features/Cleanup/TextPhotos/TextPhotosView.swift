import SwiftUI
import SwiftData

/// Photos full of text (notes, tickets, receipts, boards) taken weeks ago,
/// which are often out of date. Review them in a grid or with swipe.
struct TextPhotosView: View {
    @Environment(\.modelContext) private var modelContext
    @Environment(LibraryChangeMonitor.self) private var libraryMonitor
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    /// Read so the date badges and the age menu resolve again after an in-app
    /// language change.
    @Environment(\.locale) private var locale
    @State private var viewModel = TextPhotosViewModel()
    @State private var showDeleteConfirm = false
    @State private var isCelebrating = false
    @State private var selectedSwipeRoute: SwipeSessionRoute?
    @State private var previewPhoto: TextPhoto?
    /// The grid being previewed when the preview opened mid-scan. The live
    /// list keeps growing, which would move the photo under the user; a
    /// snapshot holds still, and is read-only.
    @State private var previewSnapshot: [AssetSummary]?
    @State private var pendingSwipeReview = false
    @State private var cellToDelete: TextPhoto?

    private let photoService = PhotoLibraryService.shared
    private let columns = ResponsiveGrid.photo()

    private enum Screen {
        case idle
        /// A scan with nothing to show yet: the full-screen progress.
        case scanning(Float)
        /// A finished scan, or a running one that already has results.
        case results
    }

    private var screen: Screen {
        switch viewModel.scanState {
        case .idle:
            return Screen.idle
        case .scanning(let progress):
            return viewModel.livePhotos.isEmpty ? Screen.scanning(progress) : Screen.results
        case .completed:
            return Screen.results
        }
    }

    var body: some View {
        VStack(spacing: 0) {
            if let message = viewModel.errorMessage {
                ToolErrorBanner(
                    message: .runtimeText(message),
                    title: .runtimeText(CleanupTool.textPhotos.name),
                    onDismiss: { viewModel.errorMessage = nil }
                )
                .padding(.horizontal, Spacing.lg)
                .padding(.top, Spacing.sm)
            }

            // One results branch for a scan with results and a finished one, so the
            // grid keeps its scroll position when the next window starts and ends.
            Group {
                switch screen {
                case .idle:
                    idleView
                        .transition(.stateTransition)
                case .scanning(let progress):
                    scanningView(progress: progress)
                        .transition(.stateTransition)
                case .results:
                    resultsView
                        .transition(.stateTransition)
                }
            }
        }
        .animation(.reduceMotionAware(.spring(response: 0.4, dampingFraction: 0.85), reduceMotion: reduceMotion), value: viewModel.scanState)
        .localizedNavigationTitle(CleanupTool.textPhotos.nameKey)
        .navigationBarTitleDisplayMode(dynamicTypeSize.isAccessibilitySize ? .inline : .automatic)
        // Items deleted elsewhere (Swipe Review, the Photos app) leave the list.
        .task {
            await viewModel.restoreSavedScan()
        }
        .task(id: libraryMonitor.generation) {
            await viewModel.pruneDeleted()
        }
        .happyPathCelebration(
            isPresented: $isCelebrating,
            statLine: L10n.format("cleared %lld photo", fallback: "cleared %lld photos", viewModel.deletedCount)
        )
        .toolbar {
            if viewModel.scanState == .completed {
                ToolbarItemGroup(placement: .topBarTrailing) {
                    if !viewModel.visiblePhotos.isEmpty {
                        SelectAllToolbarButton(
                            allSelected: viewModel.allVisibleSelected,
                            selectAll: { viewModel.selectAll() },
                            deselectAll: { viewModel.deselectAll() }
                        )
                    }
                    Menu {
                        if !viewModel.visiblePhotos.isEmpty {
                            Button {
                                HapticHelper.impact(.light)
                                selectedSwipeRoute = viewModel.swipeReviewRoute
                            } label: {
                                Label("Review with Swipe", systemImage: "hand.draw")
                            }
                            SortMenu(
                                selection: $viewModel.sortOrder,
                                options: TextPhotosViewModel.sortOptions,
                                title: \.displayName
                            )
                        }
                        Button {
                            HapticHelper.impact(.light)
                            viewModel.discardForNewScan()
                        } label: {
                            Label("New Scan", systemImage: "arrow.counterclockwise")
                        }
                    } label: {
                        Image(systemName: "ellipsis.circle")
                    }
                    .accessibilityLabel("More actions")
                }
            }
        }
        .navigationDestination(item: $selectedSwipeRoute) { route in
            SwipeSessionHostView(route: route, photoService: photoService, modelContext: modelContext)
        }
        .alert(CleanupDeletion.confirmTitle(count: viewModel.selectedIds.count), isPresented: $showDeleteConfirm) {
            Button("Cancel", role: .cancel) { }
            Button("Delete", role: .destructive) {
                Task {
                    await viewModel.deleteSelected()
                    if viewModel.errorMessage == nil && viewModel.deletedCount > 0 {
                        HappyPathReporter.fire(isCelebrating: $isCelebrating)
                    }
                }
            }
        } message: {
            Text(CleanupDeletion.confirmMessage(L10n.string("The selected photos will be deleted from Photos.")))
        }
        .alert(CleanupDeletion.confirmTitle(count: 1), isPresented: .init(
            get: { cellToDelete != nil },
            set: { if !$0 { cellToDelete = nil } }
        ), presenting: cellToDelete) { photo in
            Button("Cancel", role: .cancel) { cellToDelete = nil }
            Button("Delete", role: .destructive) {
                let id = photo.id
                cellToDelete = nil
                Task { await viewModel.delete(assetId: id) }
            }
        } message: { _ in
            Text(CleanupDeletion.confirmMessage(L10n.string("This photo will be deleted from Photos.")))
        }
        .fullScreenCover(item: $previewPhoto, onDismiss: {
            previewSnapshot = nil
            if pendingSwipeReview {
                pendingSwipeReview = false
                selectedSwipeRoute = viewModel.swipeReviewRoute
            }
        }) { photo in
            let assets = previewAssets()
            MediaPreviewView(
                assets: assets,
                startIndex: assets.firstIndex { $0.id == photo.id } ?? 0,
                photoService: photoService,
                onDelete: previewDeleteHandler(),
                accessory: previewAccessory()
            )
        }
    }

    // MARK: - Idle

    private var idleView: some View {
        ToolIdleView(
            icon: CleanupTool.textPhotos.icon,
            tint: CleanupTool.textPhotos.color,
            title: "Find Photos Full of Text",
            message: "Notes, tickets, receipts and boards you photographed are often out of date after a few weeks.",
            primaryTitle: "Start Analysis",
            primaryHint: "Reads the text in your photos on this device",
            footnote: "Screenshots and favorites are not included.",
            primaryAction: {
                HapticHelper.impact(.light)
                viewModel.startScan()
            }
        ) {
            EmptyView()
        }
        .fadeSlideIn()
    }

    // MARK: - Scanning

    private func scanningView(progress: Float) -> some View {
        ToolScanningView(
            icon: "text.magnifyingglass",
            tint: CleanupTool.textPhotos.color,
            title: "Analyzing photos...",
            progress: progress,
            onCancel: {
                HapticHelper.impact(.light)
                viewModel.cancelScan()
            },
            onStartOver: {
                SavedScanStore.removeCheckpoint(name: TextPhotosViewModel.savedName)
                viewModel.cancelScan(persistCheckpoint: false)
            },
            isPaused: viewModel.isScanPaused,
            onTogglePause: { viewModel.toggleScanPause() }
        )
    }

    // MARK: - Results

    /// The results, whether the scan is running or finished. A running scan
    /// shows its status above them and is read-only: the list is still growing,
    /// so selecting and deleting wait for the end.
    private var resultsView: some View {
        // The scan's snapshot while it runs, so matches found between two
        // snapshots do not re-render the grid.
        let photos = viewModel.isScanning ? viewModel.liveVisiblePhotos() : viewModel.visiblePhotos
        return VStack(spacing: 0) {
            if let progress = viewModel.scanProgress {
                ToolScanningBanner(
                    tint: CleanupTool.textPhotos.color,
                    progress: progress,
                    detail: L10n.format("%lld text photo", fallback: "%lld text photos", photos.count),
                    isPaused: viewModel.isScanPaused,
                    onTogglePause: { viewModel.toggleScanPause() },
                    onCancel: {
                        HapticHelper.impact(.light)
                        viewModel.cancelScan()
                    },
                    onStartOver: {
                        SavedScanStore.removeCheckpoint(name: TextPhotosViewModel.savedName)
                        viewModel.cancelScan(persistCheckpoint: false)
                    }
                )
            } else {
                LimitedLibraryBanner()
                    .padding(.horizontal, Spacing.lg)
                    .padding(.top, Spacing.sm)

                if let date = viewModel.savedScanDate {
                    SavedScanNote(date: date)
                }
            }

            AdaptiveRow(spacing: Spacing.sm) {
                ageMenu
                AdaptiveSpacer()
                if !viewModel.isScanning {
                    Text(L10n.format("%lld text photo", fallback: "%lld text photos", photos.count))
                        .font(.caption)
                        .foregroundStyle(.secondary)
                }
            }
            .padding(.horizontal, Spacing.lg)
            .padding(.vertical, Spacing.sm)

            if photos.isEmpty {
                Spacer()
                if viewModel.isScanning {
                    ProgressView()
                        .accessibilityLabel("Analyzing photos...")
                } else if viewModel.hasMore {
                    // No Scan Again here: the footer's button scans the next window
                    // and keeps what was scanned, where Scan Again would start over.
                    EmptyStateView(
                        icon: "checkmark.circle",
                        title: "All Clear",
                        message: "No photos full of text are this old.",
                        iconColor: .green
                    )
                    scanMoreFooter
                } else {
                    EmptyStateView(
                        icon: "checkmark.circle",
                        title: "All Clear",
                        message: "No photos full of text are this old.",
                        iconColor: .green,
                        actionTitle: "Scan Again"
                    ) {
                        viewModel.startScan()
                    }
                }
                Spacer()
            } else {
                ScrollView {
                    // Lazy, so the footer is built only once the user scrolls near
                    // the end of the grid: that is when it asks for the next window.
                    // Directly in the ScrollView it would appear at once.
                    LazyVStack(spacing: 0) {
                        LazyVGrid(columns: columns, spacing: Spacing.xs) {
                            ForEach(photos) { photo in
                                photoCell(photo)
                            }
                        }
                        if viewModel.hasMore {
                            scanMoreFooter
                        }
                    }
                }
            }

            if !viewModel.isScanning {
                if !viewModel.selectedIds.isEmpty {
                    CleanupActionBar {
                        Text("\(viewModel.selectedIds.count) selected \u{00B7} \(viewModel.selectedSize.formattedFileSize)")
                            .font(.caption)
                        if viewModel.isDeleting {
                            ProgressView()
                                .controlSize(.small)
                        }
                        AdaptiveSpacer()
                        Button(role: .destructive) { showDeleteConfirm = true } label: {
                            Label("Delete", systemImage: "trash")
                                .font(.headline)
                                .fixedSize(horizontal: false, vertical: true)
                        }
                        .disabled(viewModel.isDeleting)
                    }
                    .transition(.move(edge: .bottom).combined(with: .opacity))
                }

                if let note = viewModel.missingImageNote {
                    Text(note)
                        .font(.caption).foregroundStyle(.secondary).padding(.horizontal, Spacing.lg)
                }
                if let note = viewModel.failedRecognitionNote {
                    Text(note)
                        .font(.caption).foregroundStyle(.secondary).padding(.horizontal, Spacing.lg)
                }
            }
        }
    }

    /// The end of a partial scan's results. The footer starts the next window
    /// when it appears, so an app that keeps getting ended by the system shows a
    /// plain button instead, which scans only when tapped.
    @ViewBuilder
    private var scanMoreFooter: some View {
        if viewModel.allowsAutomaticScanMore {
            ScanMoreFooter(scanned: viewModel.scannedCount, total: viewModel.libraryTotal) {
                viewModel.scanMore()
            }
        } else {
            VStack(spacing: Spacing.sm) {
                Text(verbatim: L10n.format("Photos scanned: %lld of %lld", viewModel.scannedCount, viewModel.libraryTotal))
                    .font(.caption)
                    .foregroundStyle(.secondary)
                Button {
                    viewModel.scanMore()
                } label: {
                    Text("Scan More")
                        .font(.subheadline.weight(.semibold))
                }
                .buttonStyle(.bordered)
            }
            .frame(maxWidth: .infinity)
            .padding(.vertical, Spacing.lg)
        }
    }

    private var ageMenu: some View {
        let _ = locale
        return Menu {
            Picker("Age", selection: $viewModel.age) {
                ForEach(TextPhotoAge.allCases, id: \.self) { age in
                    Text(age.displayName).tag(age)
                }
            }
        } label: {
            Label(viewModel.age.displayName, systemImage: "calendar")
                .font(.subheadline.weight(.semibold))
                .frame(minHeight: 44)
        }
        .accessibilityIdentifier("textPhotosAge")
    }

    private func photoCell(_ photo: TextPhoto) -> some View {
        SelectableMediaGridCell(
            asset: photo.asset,
            photoService: photoService,
            // While scanning nothing is selectable, and `selectedIds` is not
            // read, so a refresh of it does not re-render the live grid.
            isSelected: !viewModel.isScanning && viewModel.selectedIds.contains(photo.id),
            showsSelectionToggle: !viewModel.isScanning,
            // The date, not the size: age is what makes a text photo stale.
            bottomBadgeText: photo.asset.creationDate.map { Formatters.monthYear($0) },
            isSelectionDisabled: viewModel.isScanning,
            onPreview: { openPreview(photo) },
            onToggleSelection: { viewModel.toggleSelection(photo.id) }
        ) {
            Button {
                openPreview(photo)
            } label: {
                Label("Preview", systemImage: "eye")
            }
            if !viewModel.isScanning {
                Button(role: .destructive) {
                    cellToDelete = photo
                } label: {
                    Label("Delete", systemImage: "trash")
                }
            }
        }
    }

    /// The preview's photos: the frozen list when it opened mid-scan.
    private func previewAssets() -> [AssetSummary] {
        previewSnapshot ?? viewModel.visiblePhotos.map(\.asset)
    }

    /// No delete from a preview of a still-growing scan.
    private func previewDeleteHandler() -> (@MainActor (AssetSummary) async -> Bool)? {
        guard previewSnapshot == nil else { return nil }
        return { await viewModel.delete(assetId: $0.id) }
    }

    private func previewAccessory() -> AccessoryAction? {
        guard previewSnapshot == nil else { return nil }
        return AccessoryAction(title: "Review with Swipe", systemImage: "hand.draw") {
            pendingSwipeReview = true
        }
    }

    private func openPreview(_ photo: TextPhoto) {
        previewSnapshot = viewModel.isScanning ? viewModel.liveVisiblePhotos().map(\.asset) : nil
        previewPhoto = photo
    }
}
