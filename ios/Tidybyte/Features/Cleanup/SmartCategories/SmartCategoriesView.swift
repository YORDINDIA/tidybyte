import SwiftUI
import SwiftData

// MARK: - Category UI

extension PhotoCategory {
    var title: String {
        switch self {
        case .memes: L10n.string("Memes / Social")
        case .documents: L10n.string("Documents")
        case .food: L10n.string("Food")
        case .pets: L10n.string("Pets")
        case .nature: L10n.string("Nature")
        case .selfies: L10n.string("Selfies")
        case .savedFromApps: L10n.string("Saved from Apps")
        case .other: L10n.string("Other")
        }
    }

    var icon: String {
        switch self {
        case .memes: "text.bubble"
        case .documents: "doc.text"
        case .food: "fork.knife"
        case .pets: "pawprint"
        case .nature: "leaf"
        case .selfies: "person.crop.square"
        case .savedFromApps: "square.and.arrow.down"
        case .other: "square.grid.2x2"
        }
    }

    var tint: Color {
        switch self {
        case .memes: .pink
        case .documents: .blue
        case .food: .orange
        case .pets: .brown
        case .nature: .green
        case .selfies: .purple
        case .savedFromApps: .teal
        case .other: .gray
        }
    }
}

struct SmartCategoriesView: View {
    @Environment(\.modelContext) private var modelContext
    @State private var viewModel = SmartCategoriesViewModel()
    @Environment(LibraryChangeMonitor.self) private var libraryMonitor
    @State private var showDeleteConfirm = false
    @State private var isCelebrating = false
    @State private var selectedSwipeRoute: SwipeSessionRoute?
    @State private var previewPhoto: CategorizedPhoto?
    /// The grid being previewed when the preview opened mid-scan. The live
    /// list keeps growing, which would move the photo under the user; a
    /// snapshot holds still, and is read-only.
    @State private var previewSnapshot: [AssetSummary]?
    @State private var pendingSwipeReview = false
    @State private var cellToDelete: CategorizedPhoto?
    @State private var draftSearchText = ""
    @State private var showAlbumSheet = false
    /// The categorized photos when Create Albums opened, so the sheet stays on them.
    @State private var albumPhotos: [CategorizedPhoto] = []
    @State private var organizeService: any OrganizeServicing = OrganizeServiceFactory.make()
    /// True when TidyByte has made albums for these categories. Picks the menu title.
    @State private var hasTidyByteAlbums = false

    private let photoService = PhotoLibraryService.shared

    private let columns = ResponsiveGrid.photo()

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
                    title: .runtimeText(CleanupTool.smartCategories.name),
                    onDismiss: { viewModel.errorMessage = nil }
                )
                .padding(.horizontal, Spacing.lg)
                .padding(.top, Spacing.sm)
            }

            // One results branch for a scan that shows results and a finished
            // one. A scan window starts and ends in the same view, so the grid
            // keeps the place the user scrolled to while the next window runs.
            Group {
                if viewModel.scanState == .idle {
                    idleView
                        .transition(.stateTransition)
                } else if case .scanning(let progress) = viewModel.scanState, !viewModel.hasLiveResults {
                    scanningView(progress: progress, photoCount: viewModel.analyzedPhotoCount)
                        .fadeSlideIn()
                        .transition(.stateTransition)
                } else {
                    results(
                        areCategoriesEmpty: viewModel.categorizedPhotos.isEmpty && !viewModel.isScanning,
                        savedDate: viewModel.savedScanDate
                    )
                    .transition(.stateTransition)
                }
            }
        }
        .animation(.reduceMotionAware(.spring(response: 0.4, dampingFraction: 0.85), reduceMotion: reduceMotion), value: viewModel.scanState)
        .localizedNavigationTitle("Smart Categories")
        .navigationBarTitleDisplayMode(dynamicTypeSize.isAccessibilitySize ? .inline : .automatic)
        // Items deleted elsewhere (Swipe Review, the Photos app) leave the
        // list when the library changes, instead of lingering as blanks.
        .task {
            await viewModel.restoreSavedScan()
        }
        .task {
            hasTidyByteAlbums = await organizeService.hasAlbums(kind: .category)
        }
        .task(id: libraryMonitor.generation) {
            await viewModel.pruneDeleted()
        }
        .happyPathCelebration(
            isPresented: $isCelebrating,
            statLine: L10n.format("cleared %lld photo", fallback: "cleared %lld photos", viewModel.deletedCount)
        )
        .onDisappear {
            viewModel.cancelSearch()
        }
        // A scan clears a search itself when it starts: the draft follows.
        .onChange(of: viewModel.isSearchActive) { _, isActive in
            if !isActive { draftSearchText = "" }
        }
        .toolbar {
            if viewModel.scanState == .completed {
                ToolbarItemGroup(placement: .topBarTrailing) {
                    if !viewModel.filteredPhotos.isEmpty {
                        SelectAllToolbarButton(
                            allSelected: viewModel.allVisibleSelected,
                            selectAll: { viewModel.selectAll() },
                            deselectAll: { viewModel.deselectAll() }
                        )
                    }
                    Menu {
                        if !viewModel.filteredPhotos.isEmpty {
                            Button {
                                HapticHelper.impact(.light)
                                selectedSwipeRoute = viewModel.swipeReviewRoute
                            } label: {
                                Label("Review with Swipe", systemImage: "hand.draw")
                            }
                            SortMenu(
                                selection: $viewModel.sortOrder,
                                options: SmartCategoriesViewModel.sortOptions,
                                title: \.displayName
                            )
                        }
                        if albumMenuState != .hidden {
                            Button {
                                HapticHelper.impact(.light)
                                albumPhotos = viewModel.categorizedPhotos
                                showAlbumSheet = true
                            } label: {
                                if albumMenuState == .update {
                                    Label("Update Albums…", systemImage: "rectangle.stack.badge.plus")
                                } else {
                                    Label("Create Albums…", systemImage: "rectangle.stack.badge.plus")
                                }
                            }
                        }
                        Button {
                            HapticHelper.impact(.light)
                            draftSearchText = ""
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
            SwipeSessionHostView(
                route: route,
                photoService: photoService,
                modelContext: modelContext
            )
        }
        .alert(CleanupDeletion.confirmTitle(count: viewModel.totalSelectedCount), isPresented: $showDeleteConfirm) {
            Button("Cancel", role: .cancel) { }
            Button("Delete", role: .destructive) {
                Task {
                    await viewModel.deleteSelected()
                    // C12: success feedback, gated on an actual deletion.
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
        .sheet(isPresented: $showAlbumSheet, onDismiss: {
            Task { hasTidyByteAlbums = await organizeService.hasAlbums(kind: .category) }
        }) {
            SmartCategoryAlbumSheet(
                photos: albumPhotos,
                isPartial: viewModel.hasMore,
                scannedCount: viewModel.scannedCount,
                libraryTotal: viewModel.libraryTotal,
                service: organizeService
            )
        }
    }

    // MARK: - Idle View

    private var idleView: some View {
        ToolIdleView(
            icon: "sparkles.rectangle.stack",
            tint: .pink,
            title: "Organize by Content",
            message: "Group photos into memes, documents, food, pets, nature, selfies and media saved from other apps.",
            primaryTitle: "Start Analysis",
            primaryHint: "Scans your library and sorts photos by what's in them",
            primaryAction: {
                HapticHelper.impact(.light)
                viewModel.startScan()
            }
        )
        .fadeSlideIn()
    }

    // MARK: - Scanning View

    func scanningView(progress: Float, photoCount: Int) -> ToolScanningView {
        ToolScanningView(
            icon: "sparkles.rectangle.stack",
            tint: .pink,
            title: "Sorting photos...",
            progress: progress,
            // C9: results only land at scan end, so count what's actually been
            // processed — the photo total set right after the fetch.
            detail: L10n.format(
                "%lld photos",
                fallback: "%lld photos",
                photoCount
            ),
            onCancel: {
                HapticHelper.impact(.light)
                viewModel.cancelScan()
                viewModel.cancelSearch()
            },
            onStartOver: {
                SavedScanStore.removeCheckpoint(name: SmartCategoriesViewModel.savedName)
                viewModel.cancelScan(persistCheckpoint: false)
            },
            isPaused: viewModel.isScanPaused,
            onTogglePause: { viewModel.toggleScanPause() }
        )
    }

    // MARK: - Results View

    /// The scan's status above the results, while a scan runs. Read-only: the
    /// list is still growing, so selecting and deleting wait for the end.
    private var scanBanner: some View {
        ToolScanningBanner(
            tint: .pink,
            progress: viewModel.scanProgress,
            detail: L10n.format(
                "%lld photos",
                fallback: "%lld photos",
                viewModel.analyzedPhotoCount
            ),
            isPaused: viewModel.isScanPaused,
            onTogglePause: { viewModel.toggleScanPause() },
            onCancel: {
                HapticHelper.impact(.light)
                viewModel.cancelScan()
                viewModel.cancelSearch()
            },
            onStartOver: {
                SavedScanStore.removeCheckpoint(name: SmartCategoriesViewModel.savedName)
                viewModel.cancelScan(persistCheckpoint: false)
            }
        )
    }

    /// The results of a finished scan, and of one that is still running: the
    /// scan's status replaces the search and the action bar while it runs.
    func results(areCategoriesEmpty: Bool, savedDate: Date?) -> some View {
        LimitedLibraryResults(isLoading: viewModel.isScanning) {
            if viewModel.isScanning {
                scanBanner
            } else if let date = savedDate {
                SavedScanNote(date: date)
            }

            if areCategoriesEmpty {
                Spacer()
                if viewModel.canScanMore {
                    // The next window may find some, and starts by itself.
                    // Scan Again would only continue the same scan.
                    EmptyStateView(
                        icon: "square.grid.2x2",
                        title: "Nothing to Sort",
                        message: "We couldn't sort any photos into categories.",
                        iconColor: .pink
                    )
                    scanMoreSection(isEmptyState: true)
                } else {
                    EmptyStateView(
                        icon: "square.grid.2x2",
                        title: "Nothing to Sort",
                        message: "We couldn't sort any photos into categories.",
                        iconColor: .pink,
                        actionTitle: "Scan Again"
                    ) {
                        Self.scanAgain(draft: $draftSearchText) { viewModel.startScan() }
                    }
                }
                Spacer()
            } else {
                if !viewModel.isScanning {
                    VStack(alignment: .leading, spacing: Spacing.sm) {
                        HStack(spacing: Spacing.sm) {
                            TextField("Search scanned photos", text: $draftSearchText)
                                .textFieldStyle(.roundedBorder)
                                .submitLabel(.search)
                                .onSubmit {
                                    viewModel.searchText = draftSearchText
                                    viewModel.submitSearch()
                                }
                            Button("Search") {
                                viewModel.searchText = draftSearchText
                                viewModel.submitSearch()
                            }
                            .disabled(draftSearchText.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty || viewModel.isSearching)
                            if !draftSearchText.isEmpty || viewModel.isSearchActive {
                                Button("Clear") {
                                    draftSearchText = ""
                                    viewModel.searchText = ""
                                }
                            }
                        }
                    }
                    .padding(.horizontal, Spacing.lg)
                    .padding(.vertical, Spacing.sm)
                    if viewModel.isSearching { ProgressView("Searching on device") }
                    if let message = viewModel.searchMessage {
                        Text(message).font(.caption).foregroundStyle(.secondary).padding(.horizontal, Spacing.lg)
                            .fixedSize(horizontal: false, vertical: true)
                    }
                    if viewModel.skippedAnalysisCount > 0 {
                        Text("\(viewModel.skippedAnalysisCount) photos could not be indexed from a local image.")
                            .font(.caption).foregroundStyle(.secondary).padding(.horizontal, Spacing.lg)
                            .fixedSize(horizontal: false, vertical: true)
                    }
                }
                if !viewModel.isSearchActive { categoryChips }

                if viewModel.isSearching {
                    Spacer()
                } else if viewModel.filteredPhotos.isEmpty {
                    Spacer()
                    if viewModel.isScanning {
                        ProgressView()
                    } else {
                        EmptyStateView(
                            icon: emptyStateIsPartial ? "magnifyingglass" : "checkmark.circle",
                            title: emptyStateTitle,
                            message: emptyStateMessage,
                            iconColor: emptyStateIsPartial ? Color.secondary : Color.green
                        )
                        scanMoreSection(isEmptyState: true)
                    }
                    Spacer()
                } else {
                    HStack {
                        Text("\(viewModel.filteredPhotos.count) photos \u{00B7} \(viewModel.activeCategorySize.formattedFileSize)")
                            .font(.caption)
                            .foregroundStyle(.secondary)
                        Spacer()
                    }
                    .padding(.horizontal, Spacing.lg)
                    .padding(.bottom, Spacing.sm)

                    // D-06: the saved-from-apps bucket is filename-heuristic;
                    // when it dominates the library, say so.
                    if let explanation = viewModel.categoryExplanation {
                        Text(explanation)
                            .font(.caption2)
                            .foregroundStyle(.secondary)
                            .padding(.horizontal, Spacing.lg)
                            .padding(.bottom, Spacing.sm)
                            .fixedSize(horizontal: false, vertical: true)
                    }

                    // The footer sits in a lazy stack with the grid, so it is
                    // built only when the scroll reaches the end of the grid.
                    // Beside the grid in the scroll view's own stack it would
                    // be built at once, and scan the next window the moment the
                    // results appeared.
                    ScrollView {
                        LazyVStack(spacing: 0) {
                            LazyVGrid(columns: columns, spacing: Spacing.xs) {
                                ForEach(viewModel.filteredPhotos) { photo in
                                    photoCell(photo)
                                }
                            }
                            scanMoreSection(isEmptyState: false)
                        }
                    }
                }

                // Outside the list branch: picks in other categories stay
                // reachable even when this one is empty.
                if !viewModel.isScanning, !viewModel.selectedIds.isEmpty {
                    CleanupActionBar {
                        Text(viewModel.selectedInOtherCategories > 0 ? "\(viewModel.selectedIds.count) selected (\(viewModel.selectedInOtherCategories) not shown) \u{00B7} \(viewModel.selectedSize.formattedFileSize)" : "\(viewModel.selectedIds.count) selected \u{00B7} \(viewModel.selectedSize.formattedFileSize)")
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
            }
        }
    }

    /// How much of the library the results cover, and the way to scan more.
    /// The footer scans the next window when it appears at the end of a grid.
    /// While a search is on, the grid's end is the end of the matches, not of
    /// the category, and scanning would clear the search: the button waits for a
    /// tap. So does the button of an empty state, which is on screen the moment
    /// it is built: merely opening an empty category must not start minutes of
    /// scanning. Never beside a running scan.
    @ViewBuilder
    private func scanMoreSection(isEmptyState: Bool) -> some View {
        if !viewModel.isScanning, viewModel.canScanMore {
            if viewModel.isSearchActive || isEmptyState {
                ScanMoreFooter(
                    scanned: viewModel.scannedCount,
                    total: viewModel.libraryTotal,
                    autoScan: false,
                    onScanMore: { viewModel.scanMore() }
                )
            } else {
                ScanMoreFooter(
                    scanned: viewModel.scannedCount,
                    total: viewModel.libraryTotal,
                    autoScan: viewModel.allowsAutomaticScanMore,
                    onScanMore: { viewModel.scanMore() }
                )
            }
        }
    }

    enum AlbumMenuState: Equatable {
        case hidden, create, update
    }

    /// Create Albums needs something to album and full library access. It is
    /// hidden while the library is busy, so no dead control shows. It reads
    /// Update Albums once TidyByte has made albums for these categories.
    static func albumMenuState(hasCategories: Bool, canTrustLibrary: Bool, isBusy: Bool, hasAlbums: Bool) -> AlbumMenuState {
        guard hasCategories, canTrustLibrary, !isBusy else { return .hidden }
        return hasAlbums ? .update : .create
    }

    private var albumMenuState: AlbumMenuState {
        Self.albumMenuState(
            hasCategories: !viewModel.nonEmptyCategories.isEmpty,
            canTrustLibrary: SavedScanStore.canTrustLibrary(),
            isBusy: viewModel.isScanning || viewModel.isSearching || viewModel.isDeleting,
            hasAlbums: hasTidyByteAlbums
        )
    }

    static func scanAgain(draft: Binding<String>, start: () -> Void) {
        draft.wrappedValue = ""
        start()
    }

    /// The empty category state, which reads differently when a content search
    /// filtered everything out versus when the category is genuinely empty.
    ///
    /// Both branches are literals in a `LocalizedStringKey` context so the
    /// compiler extracts them. Wrapping a ternary in `LocalizedStringKey(...)`
    /// at the call site would hide them from the extractor and leave the screen
    /// English in every language.
    private var emptyStateTitle: LocalizedStringKey {
        viewModel.isSearchActive ? "No matching photos" : (viewModel.hasMore ? "Nothing Yet" : "All Clear")
    }

    /// A partial scan found nothing in this category so far. That is not the
    /// green check of a category that is clean.
    private var emptyStateIsPartial: Bool {
        viewModel.hasMore && !viewModel.isSearchActive
    }

    private var emptyStateMessage: LocalizedStringKey {
        viewModel.isSearchActive
            ? "Submit a content search or try different words."
            : (viewModel.hasMore ? "None found in the photos scanned so far." : "No photos in this category.")
    }

    private var categoryChips: some View {
        ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: Spacing.sm) {
                ForEach(viewModel.nonEmptyCategories, id: \.self) { category in
                    let isActive = viewModel.activeCategory == category
                    Button {
                        withAnimation(.reduceMotionAware(.spring(response: 0.3, dampingFraction: 0.8), reduceMotion: reduceMotion)) {
                            viewModel.activeCategory = category
                        }
                    } label: {
                        HStack(spacing: Spacing.xs) {
                            Image(systemName: category.icon)
                                .font(.caption)
                            Text("\(category.title) (\(viewModel.count(for: category)))")
                                .font(.subheadline.weight(isActive ? .semibold : .regular))
                        }
                        .padding(.horizontal, Spacing.md)
                        .padding(.vertical, Spacing.sm)
                        .background(isActive ? category.tint : Color.secondary.opacity(0.15))
                        .foregroundStyle(isActive ? .white : .primary)
                        .clipShape(Capsule())
                    }
                    .buttonStyle(.plain)
                }
            }
            .padding(.horizontal, Spacing.lg)
            .padding(.vertical, Spacing.md)
        }
    }

    // MARK: - Photo Cell

    private func photoCell(_ photo: CategorizedPhoto) -> some View {
        SelectableMediaGridCell(
            asset: photo.asset,
            photoService: photoService,
            isSelected: viewModel.selectedIds.contains(photo.id),
            itemName: "photo",
            showsSelectionToggle: !viewModel.isScanning,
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
        previewSnapshot ?? viewModel.filteredPhotos.map(\.asset)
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

    private func openPreview(_ photo: CategorizedPhoto) {
        previewSnapshot = viewModel.isScanning ? viewModel.filteredPhotos.map(\.asset) : nil
        previewPhoto = photo
    }
}
