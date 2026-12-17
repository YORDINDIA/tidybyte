import SwiftUI
import SwiftData

struct VideoCompressionView: View {
    @State private var viewModel = VideoCompressionViewModel()
    @State private var showCompressConfirm = false
    @State private var previewStart: VideoItem?
    /// The video the trim editor is open for.
    @State private var trimTarget: AssetSummary?
    @State private var rowToDelete: VideoItem?
    @Environment(\.modelContext) private var modelContext
    @State private var isCelebrating = false
    @State private var celebrationStatLine: String?
    private let photoService = PhotoLibraryService.shared

    var body: some View {
        Group {
            if viewModel.isLoading {
                loadingView
            } else if viewModel.videoCount == 0 {
                EmptyStateView(
                    icon: "video.badge.waveform",
                    title: "No Videos",
                    message: "You don't have any videos in your library.",
                    iconColor: CleanupTool.videoCompression.color
                )
            } else {
                contentView
            }
        }
        .localizedNavigationTitle("Video Compression")
        .happyPathCelebration(isPresented: $isCelebrating, statLine: celebrationStatLine)
        .toolbar {
            ToolbarItemGroup(placement: .topBarTrailing) {
                if !viewModel.isLoading && viewModel.videoCount > 0 {
                    SelectAllToolbarButton(
                        allSelected: viewModel.allSelected,
                        selectAll: { viewModel.selectAll() },
                        deselectAll: { viewModel.deselectAll() }
                    )
                    .disabled(viewModel.isCompressing)
                }
                NavigationLink {
                    CompressionHistoryView()
                } label: {
                    Image(systemName: "clock.arrow.circlepath")
                }
                .accessibilityLabel("Compression History")
            }
        }
        .alert("Compress Videos", isPresented: $showCompressConfirm) {
            Button("Cancel", role: .cancel) { }
            Button("Compress \(viewModel.selectedIds.count) Videos") {
                viewModel.startBatchCompression(modelContext: modelContext)
            }
        } message: {
            Text(ReplaceOriginalsNotice.explainer(
                copies: L10n.string("a new, smaller copy of each video"),
                originals: L10n.string("the original videos")
            ))
        }
        // Non-modal error surface. Also covers the batch summary
        // ("Compressed 8 of 10. 2 failed."), which is a report rather than a
        // failure, so no retry is offered.
        .safeAreaInset(edge: .top, spacing: 0) {
            if let message = viewModel.errorMessage {
                ToolErrorBanner(
                    // Runtime text, so it renders verbatim. `errorMessage`
                    // holds either `error.localizedDescription` or a sentence
                    // the view model built through `L10n`, including the batch
                    // summary, which `L10n.format` localizes with a catalog key.
                    // Nothing here is a key any more, and `Text` must not apply
                    // Markdown to text that can contain a file name.
                    message: .runtimeText(message),
                    onDismiss: { viewModel.errorMessage = nil }
                )
                .padding(.horizontal, Spacing.lg)
                .padding(.vertical, Spacing.sm)
            }
            // Pre-compression headroom gate. A modal before; a banner now, so
            // the user keeps the selection and can deselect the largest items
            // instead of starting over after dismissing an alert.
            if viewModel.insufficientDiskSpace {
                ToolErrorBanner(
                    message: "There isn't enough free space to compress the selected videos. Free up some space and try again.",
                    title: "Not Enough Space",
                    onDismiss: { viewModel.insufficientDiskSpace = false }
                )
                .padding(.horizontal, Spacing.lg)
                .padding(.vertical, Spacing.sm)
            }
        }
        .alert("Delete Video", isPresented: .init(
            get: { rowToDelete != nil },
            set: { if !$0 { rowToDelete = nil } }
        ), presenting: rowToDelete) { video in
            Button("Cancel", role: .cancel) { rowToDelete = nil }
            Button("Delete", role: .destructive) {
                let id = video.id
                rowToDelete = nil
                Task { await viewModel.deleteVideo(id: id) }
            }
        } message: { video in
            Text("This will delete \(video.asset.displaySize). \(CleanupDeletion.recoverableNote)")
        }
        .originalsKeptAlert(
            // Not over the preview cover: it would fail to present there.
            // No settable state backs this condition — keptOriginals is
            // VM-owned and the preview gate is local — so a constant binding.
            isPresented: .constant(!viewModel.keptOriginals.isEmpty && previewStart == nil),
            onTryAgain: { viewModel.retryRemovingOriginals() },
            onRemoveCopies: { viewModel.removeCopies() }
        )
        .fullScreenCover(item: $previewStart) { start in
            // COMP-05: resolve the pager's assets live from the VM (via the
            // provider closure) instead of a snapshot taken at presentation, so
            // a delete inside the preview re-renders the pager against the
            // fresh list and `.onChange(of: assets)` fires.
            MediaPreviewView(
                assetsProvider: { viewModel.sortedAssets },
                startIndex: viewModel.sortedPosition(of: start.id) ?? 0,
                photoService: photoService,
                onDelete: { await viewModel.deleteVideo(id: $0.id) },
                showOriginalsKept: { !viewModel.keptOriginals.isEmpty },
                onRetryRemovingOriginals: { viewModel.retryRemovingOriginals() },
                onRemoveCopies: { viewModel.removeCopies() }
            )
        }
        .onChange(of: viewModel.batchSummary) { _, summary in
            // Success haptic only when every attempted item succeeded and at
            // least one was compressed (COMP-09 pattern).
            guard let summary else { return }
            // Kept originals leave an open decision (the "Originals Kept"
            // alert), so the batch is not a clean success, and the rating
            // sheet must not collide with that alert.
            if summary.failed == 0, summary.completed > 0, !summary.cancelled,
               viewModel.keptOriginals.isEmpty {
                HappyPathReporter.fire(
                    isCelebrating: $isCelebrating,
                    statLine: $celebrationStatLine,
                    line: L10n.format(
                        "compressed %lld video",
                        fallback: "compressed %lld videos",
                        summary.completed
                    )
                )
            }
        }
        .onDisappear {
            // Don't orphan the mutation loop when the user leaves the screen.
            viewModel.cancelCompression()
        }
        .task {
            // D1: reconcile BEFORE loading — resolving interrupted swaps may
            // delete orphaned replacements from the library, so the list loaded
            // after it never shows just-deleted orphans.
            await CompressionJournal.reconcile(modelContext: modelContext)
            await viewModel.loadIfNeeded(modelContext: modelContext)
        }
    }

    // MARK: - Loading View

    private var loadingView: some View {
        ToolLoadingView { ToolSkeletonList() }
    }

    // MARK: - Content View

    private var contentView: some View {
        VStack(spacing: 0) {
            LimitedLibraryBanner()
                .padding(.horizontal, Spacing.lg)
                .padding(.top, Spacing.sm)

            HStack {
                Text("\(viewModel.videoCount) items · \(viewModel.totalBytes.formattedFileSize)")
                    .font(.caption)
                    .foregroundStyle(.secondary)
                Spacer()
                SortMenu(
                    selection: $viewModel.sortOrder,
                    options: VideoCompressionViewModel.sortOptions,
                    title: \.displayName
                )
                .font(.caption.bold())
                .frame(minHeight: 44)
                .disabled(viewModel.isCompressing)
            }
            .padding(.horizontal, Spacing.lg)
            .padding(.vertical, Spacing.xs)

            List {
                // Ids only. Each row reads its own item from the view model, so a
                // progress tick redraws the rows on screen instead of this list.
                ForEach(viewModel.sortedIds, id: \.self) { id in
                    VideoCompressionRow(
                        viewModel: viewModel,
                        id: id,
                        photoService: photoService,
                        onPreview: { previewStart = $0 },
                        onDelete: { rowToDelete = $0 },
                        onTrim: { trimTarget = $0.asset }
                    )
                    .fadeSlideIn(delay: VideoListLayout.staggerDelay(forRow: viewModel.sortedPosition(of: id) ?? 0))
                }
            }
            .listStyle(.plain)
            .pullToRefresh { await viewModel.refresh(modelContext: modelContext) }
            // On the list, not beside the preview cover: two presentations on
            // one view can block each other.
            .fullScreenCover(item: $trimTarget) { original in
                VideoTrimEditorView(
                    asset: original,
                    // shortcut: the ledger counts the whole original, not original
                    // minus clip; pass the freed size into `deleteVideo` if that matters.
                    deleteOriginal: { _ in await viewModel.deleteVideo(id: original.id) },
                    onFinish: { _ in
                        // The new clip joins the list; a replaced original leaves it.
                        Task { await viewModel.refresh(modelContext: modelContext) }
                    }
                )
            }

            if !viewModel.selectedIds.isEmpty {
                bottomBar
            }
        }
    }

    // MARK: - Bottom Bar

    private var bottomBar: some View {
        ActionBarView {
            VStack(alignment: .leading, spacing: Spacing.xs) {
                Text("\(viewModel.selectedIds.count) selected")
                    .font(.caption.bold())
                Text(viewModel.selectedSize.formattedFileSize)
                    .font(.caption)
                    .foregroundStyle(.secondary)
                // One quality choice for the whole selection.
                if !viewModel.isCompressing {
                    Menu {
                        ForEach(CompressionPreset.presets) { preset in
                            Button {
                                viewModel.setPresetForSelected(preset)
                            } label: {
                                Text(preset.label)
                                Text(preset.description)
                            }
                        }
                    } label: {
                        // `preset.label` is a technical name ("1080p HD"), so it
                        // stays as-is; only "Mixed" is a word and goes through
                        // `L10n`. Interpolating the literal into a `Text` key
                        // would have shipped it in English.
                        Text(L10n.format("Quality: %@",
                                         viewModel.selectedPreset?.label ?? L10n.string("Mixed")))
                            .font(.caption.bold())
                            .frame(minHeight: 32)
                    }
                    .accessibilityLabel("Quality for selected items")

                    if let description = viewModel.selectedPreset?.description {
                        Text(description)
                            .font(.caption2)
                            .foregroundStyle(.secondary)
                            .lineLimit(1)
                    }
                }
            }

            Spacer()

            if viewModel.isCompressing {
                HStack(spacing: Spacing.md) {
                    ProgressView()
                    Text(ReplaceOriginalsNotice.phaseText(viewModel.phase))
                        .font(.caption)
                        .foregroundStyle(.secondary)
                        .lineLimit(2)
                    // Step 2 is one iOS alert; there is nothing left to cancel.
                    if case .savingCopies = viewModel.phase {
                        Button {
                            HapticHelper.impact(.light)
                            viewModel.cancelCompression()
                        } label: {
                            Text("Cancel")
                                .font(.subheadline.bold())
                                .foregroundStyle(.red)
                        }
                        .buttonStyle(.plain)
                        .accessibilityLabel("Cancel compression")
                    }
                }
            } else {
                Button {
                    HapticHelper.impact(.light)
                    showCompressConfirm = true
                } label: {
                    Text("Compress")
                        .font(.headline)
                        .padding(.horizontal, Spacing.xxl)
                        .padding(.vertical, Spacing.sm)
                        .background(Color.actionFill)
                        .foregroundStyle(.white)
                        .clipShape(RoundedRectangle(cornerRadius: CornerRadius.medium))
                }
                .scaleOnPress()
            }
        }
    }
}

// MARK: - Video Row

/// One row of the list. It reads its own item from the view model, so it is
/// the only view that a progress tick (or a quality pick) redraws, and it
/// always shows the current item, never a copy taken when the list was built.
private struct VideoCompressionRow: View {
    let viewModel: VideoCompressionViewModel
    let id: String
    let photoService: PhotoLibraryService
    let onPreview: (VideoItem) -> Void
    let onDelete: (VideoItem) -> Void
    let onTrim: (VideoItem) -> Void
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize

    var body: some View {
        // Nil only for the instant between a row leaving the view model and the
        // list dropping its id.
        if let video = viewModel.item(id: id) {
            videoRow(video)
        }
    }

    private func videoRow(_ video: VideoItem) -> some View {
        // At accessibility sizes the details move below the row. Beside the
        // thumbnail, the Dynamic Type text wraps one word or one character per line.
        let isAX = dynamicTypeSize.isAccessibilitySize
        let isSelected = viewModel.selectedIds.contains(video.id)
        return VStack(alignment: .leading, spacing: Spacing.xs) {
            HStack(spacing: Spacing.md) {
                // Always-visible selection checkbox. Tapping it (de)selects the row;
                // tapping anywhere else on the row opens the preview.
                Button {
                    HapticHelper.selection()
                    viewModel.toggleSelection(video.id)
                } label: {
                    Image(systemName: isSelected ? "checkmark.circle.fill" : "circle")
                        .foregroundStyle(isSelected ? .blue : .secondary)
                        .frame(minWidth: 44, minHeight: 44)
                        .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityLabel(isSelected ? "Deselect video" : "Select video")
                .accessibilityAddTraits(isSelected ? [.isButton, .isSelected] : .isButton)

                AsyncThumbnailView(assetId: video.id, modificationDate: video.asset.modificationDate, photoService: photoService)
                    .frame(width: 60, height: 60)
                    .clipShape(RoundedRectangle(cornerRadius: CornerRadius.small))
                    .overlay(alignment: .topLeading) {
                        if video.asset.isFavorite {
                            FavoriteMark().padding(Spacing.xs)
                        }
                    }
                    .overlay(alignment: .bottomLeading) {
                        Text(video.asset.formattedDuration)
                            .font(.caption2.bold())
                            .foregroundStyle(.white)
                            .padding(.horizontal, Spacing.xs)
                            .padding(.vertical, 2)
                            .background(.black.opacity(0.6))
                            .clipShape(RoundedRectangle(cornerRadius: Spacing.xs))
                            .padding(Spacing.xs)
                    }

                if isAX {
                    Spacer()
                } else {
                    videoDetails(video)
                    Spacer()
                    videoSizeColumn(video, alignment: .trailing)
                }

                if !viewModel.isCompressing {
                    Button {
                        HapticHelper.impact(.light)
                        onTrim(video)
                    } label: {
                        Image(systemName: "scissors")
                            .font(.body)
                            .foregroundStyle(Color.actionText)
                            .frame(minWidth: 44, minHeight: 44)
                            .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                    .accessibilityLabel("Trim Video")

                    Button(role: .destructive) {
                        onDelete(video)
                    } label: {
                        Image(systemName: "trash")
                            .font(.body)
                            .foregroundStyle(.red)
                            .frame(minWidth: 44, minHeight: 44)
                            .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                    .accessibilityLabel("Delete video")
                }
            }
            // At accessibility sizes the details and size go full width under the
            // row. Beside the thumbnail they got a sliver of the width.
            if isAX {
                videoDetails(video)
                videoSizeColumn(video, alignment: .leading)
            }
            // Full row width, under the row: in the middle column an error
            // got ~100 pt and was cut off.
            compressionStateLabel(video)
        }
        .contentShape(Rectangle())
        .onTapGesture { onPreview(video) }
    }

    private func videoDetails(_ video: VideoItem) -> some View {
        VStack(alignment: .leading, spacing: Spacing.xs) {
            if let date = video.asset.creationDate {
                Text(date, format: .dateTime.day().month(.abbreviated).year())
                    .font(.subheadline)
            }
            Menu {
                ForEach(CompressionPreset.presets) { preset in
                    Button {
                        viewModel.setPreset(preset, for: video.id)
                    } label: {
                        Text(preset.label)
                        Text(preset.description)
                    }
                }
            } label: {
                Text(video.selectedPreset.label)
                    .font(.caption.bold())
                    .foregroundStyle(.blue)
            }

            Text(video.asset.resolution)
                .font(.caption)
                .foregroundStyle(.secondary)
        }
    }

    private func videoSizeColumn(_ video: VideoItem, alignment: HorizontalAlignment) -> some View {
        VStack(alignment: alignment, spacing: Spacing.xs) {
            Text(video.asset.displaySize)
                .font(.headline.monospacedDigit())

            let estimated = viewModel.estimateSize(for: video)
            // A bitrate-based guess, so grey and labelled.
            if estimated < video.asset.fileSize {
                Text("est. ~\(estimated.formattedFileSize)")
                    .font(.caption)
                    .foregroundStyle(.secondary)
            }
        }
    }

    // MARK: - Compression State Label

    @ViewBuilder
    private func compressionStateLabel(_ video: VideoItem) -> some View {
        switch video.compressionState {
        case .waiting:
            EmptyView()
        case .exporting(let progress):
            ProgressView(value: progress)
                .tint(.blue)
                .frame(width: 80)
        case .copySaved:
            Label("Copy saved", systemImage: "checkmark")
                .font(.caption)
                .foregroundStyle(.secondary)
        case .completed(let saved):
            Text(saved > 0 ? "Saved \(saved.formattedFileSize)" : "No savings")
                .font(.caption)
                .foregroundStyle(saved > 0 ? .green : .secondary)
        case .keptOriginal(let reason):
            Text(reason)
                .font(.caption2)
                .foregroundStyle(.secondary)
                .fixedSize(horizontal: false, vertical: true)
        case .failed(let msg):
            // No line limit: the whole reason must be readable.
            Text(msg)
                .font(.caption2)
                .foregroundStyle(Color.destructive)
                .fixedSize(horizontal: false, vertical: true)
        }
    }
}
