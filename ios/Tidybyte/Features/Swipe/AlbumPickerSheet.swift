import SwiftUI
import UIKit

struct AlbumPickerSheet: View {
    let photoService: PhotoLibraryService
    var assetId: String? = nil
    /// Returns nil on success, or a user-facing error message. Failures are
    /// surfaced HERE, inside the sheet — the session view's error alert sits
    /// behind this presentation and would never be seen (B4).
    let onAlbumSelected: (String) async -> String?
    let onSkip: () -> Void
    var fetchAlbums: @MainActor (PhotoLibraryService) async -> (albums: [AlbumInfo], emptyReason: AlbumListEmptyReason?) = {
        await AlbumSheetLoader.load(photoService: $0, editableOnly: true)
    }
    var title = "Add to Album"
    /// The bottom button's title. Nil hides the bottom bar.
    var skipTitle: LocalizedStringKey? = "Keep Without Album"
    /// Set, "New Album" reports the choice and dismisses, instead of creating
    /// the album inline.
    var onNewAlbum: (() -> Void)? = nil

    @State private var albumState = AlbumSheetState()
    @State private var showNewAlbumField = false
    @State private var newAlbumName = ""
    @State private var searchText = ""
    @State private var memberAlbumIds: Set<String> = []
    @State private var errorMessage: String?
    @Environment(\.dismiss) private var dismiss
    private var recentAlbumIds: [String] {
        AppPreferences.recentAlbumIds()
    }

    private var filteredAlbums: [AlbumInfo] {
        let query = searchText.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !query.isEmpty else { return albumState.albums }
        return albumState.albums.filter { $0.title.localizedCaseInsensitiveContains(query) }
    }

    var recentAlbums: [AlbumInfo] {
        let recentIds = Array(recentAlbumIds.prefix(5))
        return recentIds.compactMap { id in albumState.albums.first { $0.id == id } }
    }

    var body: some View {
        NavigationStack {
            Group {
                if albumState.isLoading {
                    ProgressView("Loading albums...")
                        .frame(maxWidth: .infinity, maxHeight: .infinity)
                } else if let reason = albumState.emptyReason {
                    // No album list to show under this permission state, so the
                    // whole body becomes the fix.
                    ScrollView {
                        PhotoRecoveryCard(presentation: reason.recovery) { action in
                            switch action {
                            case .retry:
                                Task { await loadAlbums() }
                            case .addPhotos, .openSettings:
                                PhotoRecoveryPresentation.Action.perform(action)
                            }
                        }
                        .padding(.vertical, Spacing.xl)
                    }
                } else {
                    ScrollView {
                        VStack(alignment: .leading, spacing: 20) {
                            // New Album
                            if showNewAlbumField {
                                newAlbumSection
                            } else {
                                Button {
                                    if let onNewAlbum {
                                        onNewAlbum()
                                        dismiss()
                                    } else {
                                        showNewAlbumField = true
                                    }
                                } label: {
                                    Label("New Album", systemImage: "plus.rectangle.on.folder")
                                        .font(.headline)
                                }
                                .padding(.horizontal)
                            }

                            // Recent Albums
                            if searchText.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty, !recentAlbums.isEmpty {
                                VStack(alignment: .leading, spacing: 8) {
                                    Text("Recent")
                                        .font(.headline)
                                        .padding(.horizontal)

                                    ScrollView(.horizontal, showsIndicators: false) {
                                        HStack(spacing: 12) {
                                            ForEach(recentAlbums) { album in
                                                albumCard(album)
                                            }
                                        }
                                        .padding(.horizontal)
                                    }
                                }
                            }

                            // All Albums
                            VStack(alignment: .leading, spacing: 8) {
                                Text("All Albums")
                                    .font(.headline)
                                    .padding(.horizontal)

                                if filteredAlbums.isEmpty {
                                    EmptyStateView(
                                        icon: "rectangle.stack",
                                        title: "No Albums",
                                        message: albumState.albums.isEmpty
                                            ? "No albums with photos were found."
                                            : "Try a different search term.",
                                        iconColor: .secondary
                                    )
                                    .frame(maxWidth: .infinity)
                                    .padding(.vertical, Spacing.xl)
                                } else {
                                    LazyVGrid(columns: ResponsiveGrid.photo(spacing: Spacing.md), spacing: Spacing.md) {
                                        ForEach(filteredAlbums) { album in
                                            albumGridItem(album)
                                        }
                                    }
                                    .padding(.horizontal)
                                }
                            }
                        }
                        .padding(.vertical)
                    }
                    .searchable(text: $searchText, prompt: "Search")
                    .pullToRefresh {
                        await loadAlbums()
                    }
                }
            }
            .safeAreaInset(edge: .bottom) {
                if let skipTitle {
                    ActionBarView {
                        Button {
                            onSkip()
                            dismiss()
                        } label: {
                            SecondaryActionLabel(title: skipTitle)
                        }
                        .disabled(albumState.edit != nil)
                    }
                }
            }
            .localizedNavigationTitle(title)
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                // Cancel puts the card back on the deck (the sheet's onDismiss
                // cancels the pending keep).
                ToolbarItem(placement: .topBarLeading) {
                    Button("Cancel") {
                        dismiss()
                    }
                    // A running add would still file the photo after Cancel.
                    .disabled(albumState.edit != nil)
                }
            }
        }
        .modifier(AlbumSheetReload(emptyReason: albumState.emptyReason) { await loadAlbums() })
        // Non-modal error surface inside the sheet (B4): the session view sits
        // behind this presentation, so the failure must surface here — as a
        // banner rather than a modal, so the album list stays usable.
        .safeAreaInset(edge: .top, spacing: 0) {
            if let message = errorMessage {
                ToolErrorBanner(
                    // Runtime text, so it renders verbatim: either a failure
                    // the parent session already localized, or the system's
                    // `localizedDescription`. Looking it up as a key would miss,
                    // and `Text` would apply Markdown to it.
                    message: .runtimeText(message),
                    title: .key("Add to Album"),
                    onDismiss: { errorMessage = nil }
                )
                .padding(.horizontal, Spacing.lg)
                .padding(.vertical, Spacing.sm)
            }
        }
        .interactiveDismissDisabled(albumState.edit != nil)
    }

    // MARK: - New Album Section

    private var newAlbumSection: some View {
        HStack {
            TextField("Album name", text: $newAlbumName)
                .textFieldStyle(.roundedBorder)

            Button {
                createAlbum()
            } label: {
                if albumState.edit == .create {
                    ProgressView()
                } else {
                    Text("Create")
                        .bold()
                }
            }
            .disabled(newAlbumName.trimmingCharacters(in: .whitespaces).isEmpty || albumState.edit != nil)

            Button {
                showNewAlbumField = false
                newAlbumName = ""
            } label: {
                Image(systemName: "xmark.circle.fill")
                    .foregroundStyle(.secondary)
                    .frame(minWidth: 44, minHeight: 44)
                    .contentShape(Rectangle())
            }
            .accessibilityLabel("Cancel new album")
        }
        .padding(.horizontal)
    }

    // MARK: - Album Card (Horizontal Recent)

    private func albumCard(_ album: AlbumInfo) -> some View {
        AlbumChoiceButton(state: albumState, action: { selectAlbum(album) }) {
            VStack(spacing: 4) {
                AsyncAlbumThumbnail(assetId: album.thumbnailAssetId, photoService: photoService)
                    .frame(width: 100, height: 100)
                    .clipShape(RoundedRectangle(cornerRadius: 8))
                    .overlay(alignment: .topTrailing) {
                        if memberAlbumIds.contains(album.id) {
                            Image(systemName: "checkmark.circle.fill")
                                .font(.caption)
                                .foregroundStyle(.white, Color.successFill)
                                .padding(4)
                        }
                    }

                Text(verbatim: album.title)
                    .font(.caption)
                    .lineLimit(1)
                    .foregroundStyle(.primary)

                Text("\(album.count)")
                    .font(.caption2)
                    .foregroundStyle(.secondary)
            }
            .frame(width: 112)
            .contentShape(Rectangle())
        }
    }

    // MARK: - Album Grid Item

    private func albumGridItem(_ album: AlbumInfo) -> some View {
        AlbumChoiceButton(state: albumState, action: { selectAlbum(album) }) {
            VStack(spacing: 6) {
                Color.clear
                    .aspectRatio(1, contentMode: .fit)
                    .overlay {
                        AsyncAlbumThumbnail(assetId: album.thumbnailAssetId, photoService: photoService)
                    }
                    .clipped()
                    .clipShape(RoundedRectangle(cornerRadius: 8))
                    .overlay(alignment: .topTrailing) {
                        if memberAlbumIds.contains(album.id) {
                            Image(systemName: "checkmark.circle.fill")
                                .font(.caption)
                                .foregroundStyle(.white, Color.successFill)
                                .padding(4)
                        }
                    }

                VStack(spacing: 2) {
                    Text(verbatim: album.title)
                        .font(.caption)
                        .lineLimit(1)
                    Text("\(album.count)")
                        .font(.caption2)
                        .foregroundStyle(.secondary)
                }
            }
            .foregroundStyle(.primary)
        }
    }

    // MARK: - Actions

    private func loadAlbums() async {
        await albumState.load { await fetchAlbums(photoService) }
        if let assetId {
            memberAlbumIds = Set(await photoService.userAlbumIdentifiers(containing: assetId))
        }
    }

    private func selectAlbum(_ album: AlbumInfo) {
        albumState.perform(.add) { await finishAdding(to: album.id) }
    }

    private func createAlbum() {
        let name = newAlbumName.trimmingCharacters(in: .whitespaces)
        guard !name.isEmpty else { return }
        albumState.perform(.create) {
            do {
                let id = try await photoService.createAlbum(name: name)
                await finishAdding(to: id)
            } catch {
                errorMessage = L10n.format("Failed to create album: %@", error.localizedDescription)
            }
        }
    }

    private func finishAdding(to id: String) async {
        if let failure = await onAlbumSelected(id) {
            errorMessage = failure
            return
        }
        saveRecentAlbum(id)
        dismiss()
    }

    private func saveRecentAlbum(_ id: String) {
        var recents = AppPreferences.recentAlbumIds()
        recents.removeAll { $0 == id }
        recents.insert(id, at: 0)
        recents = Array(recents.prefix(5))
        AppPreferences.saveRecentAlbumIds(recents)
    }
}

/// Used by both the recent album strip and the main album grid.
struct AlbumChoiceButton<Label: View>: View {
    let state: AlbumSheetState
    let action: () -> Void
    @ViewBuilder let label: () -> Label

    var body: some View {
        Button(action: action, label: label)
            .disabled(state.edit != nil)
    }
}

// MARK: - Async Album Thumbnail

/// Thin wrapper over the shared `AsyncThumbnailView` (same cache, same 200px
/// target) that tolerates a missing thumbnail asset with an album-specific
/// placeholder. Replaces the private copy of the loading logic (de-slop).
struct AsyncAlbumThumbnail: View {
    let assetId: String?
    let photoService: PhotoLibraryService

    var body: some View {
        if let assetId {
            AsyncThumbnailView(assetId: assetId, photoService: photoService)
        } else {
            Rectangle()
                .fill(Color(.systemGray5))
                .overlay {
                    Image(systemName: "photo.on.rectangle")
                        .foregroundStyle(.secondary)
                }
        }
    }
}
