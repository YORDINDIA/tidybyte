import SwiftUI

struct MediaCleanerView: View {
    @State private var viewModel: MediaCleanerViewModel
    @Environment(LibraryChangeMonitor.self) private var libraryMonitor
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    @State private var previewAsset: AssetSummary?
    @State private var pendingDeletion: Set<String> = []
    @State private var showAlbums = false
    @State private var draftAlbums: Set<String> = []

    init(tool: CleanupTool) {
        _viewModel = State(initialValue: MediaCleanerViewModel(tool: tool))
    }

    static func deletionMessage(count: Int) -> String {
        CleanupDeletion.confirmMessage(count == 1
            ? L10n.string("This item will be deleted from Photos.")
            : L10n.string("The selected items will be deleted from Photos."))
    }

    var body: some View {
        VStack(spacing: Spacing.sm) {
            ScrollView {
                VStack(spacing: Spacing.sm) {
                    LimitedLibraryBanner()
                    if viewModel.tool == .chatMedia {
                        Text("Albums group this media; their names do not verify which app saved it. Deleting removes items from Photos, not from chat storage.")
                            .font(.caption).foregroundStyle(.secondary)
                            .fixedSize(horizontal: false, vertical: true)
                            .padding(.horizontal, Spacing.lg)
                        Picker("Album", selection: $viewModel.activeAlbumID) {
                            Text("All albums").tag(String?.none)
                            ForEach(viewModel.selectedAlbums) { album in
                                Text(album.title).tag(Optional(album.id))
                            }
                        }
                        .pickerStyle(.menu)
                    }
                    let filterLayout = dynamicTypeSize.isAccessibilitySize
                        ? AnyLayout(VStackLayout(alignment: .leading)) : AnyLayout(HStackLayout())
                    filterLayout {
                        if viewModel.tool == .chatMedia {
                            Picker("Media", selection: $viewModel.mediaFilter) {
                                ForEach(MediaFilter.allCases, id: \.self) { Text($0.displayName).tag($0) }
                            }
                        }
                        if !dynamicTypeSize.isAccessibilitySize { Spacer() }
                        Picker("Sort", selection: $viewModel.sortOrder) {
                            ForEach(MediaSortOrder.options(includingVideos: viewModel.listsVideos), id: \.self) { Text($0.displayName).tag($0) }
                        }
                        .pickerStyle(.menu)
                        .accessibilityIdentifier("mediaSort")
                    }
                    .padding(.horizontal, Spacing.lg)
                    Text("\(viewModel.filteredAssets.count) items · \(viewModel.filteredSizeLabel)")
                        .font(.caption).foregroundStyle(.secondary)
                        .padding(.horizontal, Spacing.lg)
                    if let error = viewModel.errorMessage {
                        // Both are runtime text, so both render verbatim: the
                        // view model's message, and the tool's name, which
                        // `CleanupTool.name` already resolved through `L10n`.
                        // A lookup would miss and `Text` would Markdown-parse
                        // the message.
                        ToolErrorBanner(
                            message: .runtimeText(error),
                            title: .runtimeText(viewModel.tool.name),
                            onDismiss: { viewModel.errorMessage = nil }
                        )
                    }
                    if viewModel.isLoading && viewModel.assets.isEmpty {
                        ProgressView("Loading media").padding(Spacing.xl)
                    } else {
                        if viewModel.filteredAssets.isEmpty {
                            EmptyStateView(
                                icon: viewModel.tool.icon,
                                title: "No matching media",
                                message: emptyMessage,
                                actionTitle: viewModel.tool == .chatMedia ? "Albums" : "Refresh",
                                action: {
                                    if viewModel.tool == .chatMedia {
                                        draftAlbums = viewModel.albumIDs
                                        showAlbums = true
                                    } else {
                                        Task { await viewModel.load() }
                                    }
                                }
                            )
                        }
                        LazyVGrid(columns: ResponsiveGrid.photo(), spacing: Spacing.xs) {
                            ForEach(viewModel.filteredAssets) { asset in cell(asset) }
                        }
                        .padding(Spacing.xs)
                    }
                }
            }
            .pullToRefresh { await viewModel.load() }
            if !viewModel.visibleSelectedIDs.isEmpty {
                CleanupActionBar {
                    Text("\(viewModel.visibleSelectedIDs.count) selected")
                    AdaptiveSpacer()
                    if viewModel.isDeleting { ProgressView() }
                    MediaDeletionButton(model: viewModel, ids: viewModel.visibleSelectedIDs, confirm: { pendingDeletion = $0 }) {
                        Text("Delete")
                    }
                }
            }
        }
        .localizedNavigationTitle(viewModel.tool.nameKey)
        .navigationBarTitleDisplayMode(dynamicTypeSize.isAccessibilitySize ? .inline : .automatic)
        .toolbar {
            ToolbarItemGroup(placement: .topBarTrailing) {
                if !viewModel.filteredAssets.isEmpty {
                    SelectAllToolbarButton(
                        allSelected: viewModel.allVisibleSelected,
                        selectAll: { viewModel.selectedIDs.formUnion(viewModel.filteredAssets.map(\.id)) },
                        deselectAll: { viewModel.selectedIDs.subtract(viewModel.filteredAssets.map(\.id)) }
                    )
                    .disabled(viewModel.isLoading || viewModel.isDeleting)
                }
                if viewModel.tool == .chatMedia {
                    Button("Albums") {
                        draftAlbums = viewModel.albumIDs
                        showAlbums = true
                    }.disabled(viewModel.isLoading || viewModel.isDeleting)
                }
            }
        }
        .task(id: libraryMonitor.generation) { await viewModel.load() }
        .alert(CleanupDeletion.confirmTitle(count: pendingDeletion.count), isPresented: Binding(
            get: { !pendingDeletion.isEmpty }, set: { if !$0 { pendingDeletion = [] } }
        )) {
            Button("Cancel", role: .cancel) { pendingDeletion = [] }
            Button("Delete", role: .destructive) {
                let ids = pendingDeletion
                pendingDeletion = []
                Task { _ = await viewModel.delete(ids: ids) }
            }
        } message: {
            Text(Self.deletionMessage(count: pendingDeletion.count))
        }
        .fullScreenCover(item: $previewAsset) { asset in
            MediaPreviewView(assets: viewModel.filteredAssets,
                startIndex: viewModel.filteredAssets.firstIndex { $0.id == asset.id } ?? 0,
                photoService: .shared, onDelete: { await viewModel.delete(ids: [$0.id]) })
        }
        .sheet(isPresented: $showAlbums) {
            NavigationStack {
                List(viewModel.albums) { album in
                    Toggle(isOn: Binding(get: { draftAlbums.contains(album.id) }, set: { selected in
                        if selected { draftAlbums.insert(album.id) } else { draftAlbums.remove(album.id) }
                    })) {
                        Text("\(album.title) (\(album.count))")
                    }
                }
                .overlay { if viewModel.albums.isEmpty { Text("No accessible user albums.") } }
                .localizedNavigationTitle("Chat albums")
                .toolbar {
                    ToolbarItem(placement: .cancellationAction) { Button("Cancel") { showAlbums = false } }
                    ToolbarItem(placement: .confirmationAction) {
                        Button("Done") {
                            let ids = draftAlbums
                            showAlbums = false
                            Task { await viewModel.saveAlbums(ids) }
                        }
                    }
                }
            }
        }
    }

    /// Why the grid is empty. Chat-media and screen-recordings tools share this
    /// view, and "no results" means something different in each: the chat tool
    /// is album-filtered, the recordings tool has no filter to change.
    ///
    /// Written as a `LocalizedStringKey` computed property rather than
    /// `LocalizedStringKey(someString)` at the call site. The initializer takes
    /// a `String`, so it hides both literals from the compiler's string
    /// extractor and neither sentence reaches the catalog. Here each branch is
    /// a literal in a `LocalizedStringKey` context, which is what the extractor
    /// looks for.
    private var emptyMessage: LocalizedStringKey {
        viewModel.tool == .chatMedia
            ? "Choose albums or change your filters."
            : "No screen recordings were found."
    }

    private func cell(_ asset: AssetSummary) -> some View {
        SelectableMediaGridCell(
            asset: asset,
            photoService: .shared,
            isSelected: viewModel.selectedIDs.contains(asset.id),
            itemName: asset.filename ?? L10n.string("media"),
            previewAccessibilityLabel: "Preview \(asset.filename ?? L10n.string("media")), \(asset.displaySize)",
            bottomBadgeText: asset.mediaType == .video ? "\(asset.formattedDuration) · \(asset.displaySize)" : asset.displaySize,
            isSelectionDisabled: viewModel.isDeleting,
            onPreview: { previewAsset = asset },
            onToggleSelection: { viewModel.selectedIDs.toggle(asset.id) }
        ) {
            Button {
                previewAsset = asset
            } label: {
                Label("Preview", systemImage: "eye")
            }
            MediaDeletionButton(model: viewModel, ids: [asset.id], confirm: { pendingDeletion = $0 }) {
                Label("Delete", systemImage: "trash")
            }
        }
    }
}

/// Shared by the selection bar and a single item's context menu. Check the
/// current operation again on activation because an open menu can outlive it.
struct MediaDeletionButton<Label: View>: View {
    let model: MediaCleanerViewModel
    let ids: Set<String>
    let confirm: (Set<String>) -> Void
    @ViewBuilder var label: Label

    var body: some View {
        Button(role: .destructive, action: requestConfirmation) { label }
            .disabled(model.isDeleting)
    }

    func requestConfirmation() {
        guard !model.isDeleting, !ids.isEmpty else { return }
        confirm(ids)
    }
}
