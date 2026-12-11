import SwiftUI
import SwiftData

struct PhotoCompressionView: View {
    @State private var viewModel = PhotoCompressionViewModel()
    @State private var showCompressConfirm = false
    @State private var previewStart: PhotoItem?
    @State private var rowToDelete: PhotoItem?
    @Environment(\.modelContext) private var modelContext
    @State private var isCelebrating = false
    @State private var celebrationStatLine: String?
    private let photoService = PhotoLibraryService.shared

    func results(isLoading: Bool, isEmpty: Bool, filterHidesPhotos: Bool) -> some View {
        LimitedLibraryResults(isLoading: isLoading) {
            if isLoading {
                loadingView
            } else if isEmpty, filterHidesPhotos {
                EmptyStateView(
                    icon: CleanupTool.photoCompression.icon,
                    title: "No Large Photos",
                    message: "No photos over \(PhotoCompressionPolicy.minimumMegabytes) MB are left to compress. HEIC photos are already small.",
                    iconColor: CleanupTool.photoCompression.color,
                    actionTitle: "Show All Photos"
                ) {
                    viewModel.showAllPhotos = true
                }
            } else if isEmpty {
                EmptyStateView(
                    icon: CleanupTool.photoCompression.icon,
                    title: "No Photos",
                    message: "You don't have any photos to compress.",
                    iconColor: CleanupTool.photoCompression.color
                )
            } else {
                contentView
            }
        }
    }

    var body: some View {
        results(isLoading: viewModel.isLoading, isEmpty: viewModel.listedCount == 0, filterHidesPhotos: viewModel.filterHidesPhotos)
        .localizedNavigationTitle("Photo Compression")
        .happyPathCelebration(isPresented: $isCelebrating, statLine: celebrationStatLine)
        .toolbar {
            ToolbarItemGroup(placement: .topBarTrailing) {
                if !viewModel.isLoading && viewModel.listedCount > 0 {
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
        .alert("Compress Photos", isPresented: $showCompressConfirm) {
            Button("Cancel", role: .cancel) { }
            Button("Compress \(viewModel.selectedIds.count) Photos") {
                viewModel.startBatchCompression(modelContext: modelContext)
            }
        } message: {
            Text(viewModel.deleteOriginals
                 ? ReplaceOriginalsNotice.explainer(
                    copies: L10n.string("a new, smaller copy of each photo"),
                    originals: L10n.string("the original photos"))
                 : L10n.string("TidyByte saves a new, smaller copy of each photo and keeps the originals. You get both versions in your library."))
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
                    message: "There isn't enough free space to compress the selected photos. Free up some space and try again.",
                    title: "Not Enough Space",
                    onDismiss: { viewModel.insufficientDiskSpace = false }
                )
                .padding(.horizontal, Spacing.lg)
                .padding(.vertical, Spacing.sm)
            }
        }
        .alert("Delete Photo", isPresented: .init(
            get: { rowToDelete != nil },
            set: { if !$0 { rowToDelete = nil } }
        ), presenting: rowToDelete) { photo in
            Button("Cancel", role: .cancel) { rowToDelete = nil }
            Button("Delete", role: .destructive) {
                let id = photo.id
                rowToDelete = nil
                Task { await viewModel.deletePhoto(id: id) }
            }
        } message: { photo in
            Text("This will delete \(photo.asset.displaySize). \(CleanupDeletion.recoverableNote)")
        }
        .originalsKeptAlert(
            // Not over the preview cover: it would fail to present there.
            // No settable state backs this condition — keptOriginals is
            // VM-owned and the preview gate is local — so a constant binding.
            isPresented: .constant(!viewModel.keptOriginals.isEmpty && previewStart == nil),
            onTryAgain: { viewModel.retryRemovingOriginals() },
            onRemoveCopies: { viewModel.removeCopies() },
            onKeepBoth: { viewModel.keepBoth() }
        )
        .fullScreenCover(item: $previewStart) { start in
            // COMP-05: resolve the pager's assets live from the VM (via the
            // provider closure) instead of a snapshot taken at presentation, so
            // a delete inside the preview re-renders the pager against the
            // fresh list and `.onChange(of: assets)` fires.
            MediaPreviewView(
                assetsProvider: { viewModel.displayAssets },
                startIndex: viewModel.sortedIds.firstIndex(of: start.id) ?? 0,
                photoService: photoService,
                onDelete: { await viewModel.deletePhoto(id: $0.id) },
                showOriginalsKept: { !viewModel.keptOriginals.isEmpty },
                onRetryRemovingOriginals: { viewModel.retryRemovingOriginals() },
                onRemoveCopies: { viewModel.removeCopies() },
                onKeepBoth: { viewModel.keepBoth() }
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
                        "compressed %lld photo",
                        fallback: "compressed %lld photos",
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
            filterRow
            List {
                // Ids, not items: each row reads its own item (`PhotoCompressionRow`),
                // so a progress tick redraws the visible rows and never walks the list.
                ForEach(viewModel.sortedIds, id: \.self) { id in
                    PhotoCompressionRow(
                        id: id,
                        viewModel: viewModel,
                        photoService: photoService,
                        previewStart: $previewStart,
                        rowToDelete: $rowToDelete
                    )
                    .fadeSlideIn(delay: viewModel.staggerDelay(for: id))
                }
            }
            .listStyle(.plain)
            .pullToRefresh { await viewModel.refresh(modelContext: modelContext) }

            if !viewModel.selectedIds.isEmpty {
                PhotoCompressionBottomBar(viewModel: viewModel, showCompressConfirm: $showCompressConfirm)
            }
        }
    }

    /// States what the list shows, with one button to widen or narrow it.
    private var filterRow: some View {
        VStack(alignment: .leading, spacing: Spacing.xs) {
            HStack(spacing: Spacing.sm) {
                Text(viewModel.showAllPhotos
                     ? "\(viewModel.listedCount) photos"
                     : "\(viewModel.listedCount) photos over \(PhotoCompressionPolicy.minimumMegabytes) MB that can shrink")
                    .font(.caption)
                    .foregroundStyle(.secondary)
                Spacer()
                Menu {
                    Picker("Sort", selection: $viewModel.sortOrder) {
                        ForEach(PhotoCompressionSortOrder.allCases) { order in
                            Text(order.label).tag(order)
                        }
                    }
                } label: {
                    Label("Sort", systemImage: "arrow.up.arrow.down")
                        .font(.caption.bold())
                        .frame(minHeight: 44)
                }
                .accessibilityLabel("Sort photos")
                Button(viewModel.showAllPhotos ? "Show Large Only" : "Show All") {
                    viewModel.showAllPhotos.toggle()
                }
                .font(.caption.bold())
                .frame(minHeight: 44)
                .disabled(viewModel.isCompressing)
            }

            if !viewModel.selectedIds.isEmpty && !viewModel.isCompressing {
                HStack(spacing: Spacing.md) {
                    Toggle("Delete Originals", isOn: $viewModel.deleteOriginals)
                        .font(.caption)
                        .toggleStyle(.switch)
                        .controlSize(.mini)
                    Spacer()
                    Button {
                        viewModel.measureSelected()
                    } label: {
                        Label(
                            viewModel.isMeasuring ? L10n.string("Checking sizes…") : L10n.string("Check Result Sizes"),
                            systemImage: "scalemass"
                        )
                        .font(.caption.bold())
                    }
                    .disabled(viewModel.isMeasuring)
                }
                .padding(.bottom, Spacing.xs)
            }
        }
        .padding(.horizontal, Spacing.lg)
    }
}

// MARK: - Photo Row

/// One row of the list. It is given only the photo's id and reads the current
/// item from the view model itself, so a progress tick (a write to
/// `viewModel.photos`) redraws the rows on screen and the screen around the
/// list is left alone. It can never draw an older copy of the item.
private struct PhotoCompressionRow: View {
    let id: String
    let viewModel: PhotoCompressionViewModel
    let photoService: PhotoLibraryService
    @Binding var previewStart: PhotoItem?
    @Binding var rowToDelete: PhotoItem?
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize

    var body: some View {
        // A row whose photo just left the list shows nothing until the list
        // catches up.
        if let photo = viewModel.item(id: id) {
            row(photo)
        }
    }

    private func row(_ photo: PhotoItem) -> some View {
        // At accessibility sizes the details move below the row. Beside the
        // thumbnail, the Dynamic Type text wraps one word or one character per line.
        let isAX = dynamicTypeSize.isAccessibilitySize
        return VStack(alignment: .leading, spacing: Spacing.xs) {
            HStack(spacing: Spacing.md) {
                // Always-visible selection checkbox. Tapping it (de)selects the row;
                // tapping anywhere else on the row opens the preview.
                Button {
                    HapticHelper.selection()
                    viewModel.toggleSelection(photo.id)
                } label: {
                    Image(systemName: viewModel.selectedIds.contains(photo.id) ? "checkmark.circle.fill" : "circle")
                        .foregroundStyle(viewModel.selectedIds.contains(photo.id) ? .blue : .secondary)
                        .frame(minWidth: 44, minHeight: 44)
                        .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityLabel(viewModel.selectedIds.contains(photo.id) ? "Deselect photo" : "Select photo")
                .accessibilityAddTraits(viewModel.selectedIds.contains(photo.id) ? [.isButton, .isSelected] : .isButton)

                AsyncThumbnailView(assetId: photo.id, modificationDate: photo.asset.modificationDate, photoService: photoService)
                    .frame(width: 60, height: 60)
                    .clipShape(RoundedRectangle(cornerRadius: CornerRadius.small))
                    .overlay(alignment: .bottomLeading) {
                        if photo.asset.isFavorite {
                            FavoriteMark().padding(Spacing.xs)
                        }
                    }

                if isAX {
                    Spacer()
                } else {
                    photoDetails(photo)
                    Spacer()
                    photoSizeColumn(photo, alignment: .trailing)
                }

                if !viewModel.isCompressing {
                    Button(role: .destructive) {
                        rowToDelete = photo
                    } label: {
                        Image(systemName: "trash")
                            .font(.body)
                            .foregroundStyle(.red)
                            .frame(minWidth: 44, minHeight: 44)
                            .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                    .accessibilityLabel("Delete photo")
                }
            }
            // At accessibility sizes the details and size go full width under the
            // row. Beside the thumbnail they got a sliver of the width.
            if isAX {
                photoDetails(photo)
                photoSizeColumn(photo, alignment: .leading)
            }
            // Full row width, under the row: in the middle column an error
            // got ~100 pt and was cut off.
            compressionStateLabel(photo)
        }
        .contentShape(Rectangle())
        .onTapGesture { previewStart = photo }
    }

    private func photoDetails(_ photo: PhotoItem) -> some View {
        VStack(alignment: .leading, spacing: Spacing.xs) {
            if let date = photo.asset.creationDate {
                Text(date, format: .dateTime.day().month(.abbreviated).year())
                    .font(.subheadline)
            }
            Menu {
                ForEach(PhotoCompressionPreset.presets) { preset in
                    Button(preset.label) {
                        viewModel.setPreset(preset, for: photo.id)
                    }
                }
                Section("Max File Size") {
                    ForEach(PhotoCompressionPreset.maxSizeChoicesMB, id: \.self) { mb in
                        let preset = PhotoCompressionPreset.maxSize(megabytes: mb)
                        Button(preset.label) { viewModel.setPreset(preset, for: photo.id) }
                    }
                }
            } label: {
                Text(photo.selectedPreset.label)
                    .font(.caption.bold())
                    .foregroundStyle(.blue)
            }

            Text(photo.asset.resolution)
                .font(.caption)
                .foregroundStyle(.secondary)
        }
    }

    private func photoSizeColumn(_ photo: PhotoItem, alignment: HorizontalAlignment) -> some View {
        VStack(alignment: alignment, spacing: Spacing.xs) {
            Text(photo.asset.displaySize)
                .font(.headline.monospacedDigit())

            // A rough guess, so grey and labelled. HEIC is already
            // efficient: a guess there would promise savings that rarely
            // happen.
            let estimated = viewModel.estimateSize(for: photo)
            if let measured = viewModel.measuredSize(for: photo) {
                // Real size from "Check Sizes"; 0 means the limit can't be reached.
                Text(measured > 0 ? "→ \(measured.formattedFileSize)" : "Can't fit")
                    .font(.caption.bold())
                    .foregroundStyle(measured > 0 && measured < photo.asset.fileSize ? Color.success : .secondary)
            } else if PhotoCompressionViewModel.isAlreadyUnderTarget(photo.asset, preset: photo.selectedPreset) {
                Text("Already under limit")
                    .font(.caption)
                    .foregroundStyle(.secondary)
            } else if estimated < photo.asset.fileSize, !photo.asset.isHEIC || photo.selectedPreset.targetBytes != nil {
                Text("est. ~\(estimated.formattedFileSize)")
                    .font(.caption)
                    .foregroundStyle(.secondary)
            }
        }
    }

    // MARK: - Compression State Label

    @ViewBuilder
    private func compressionStateLabel(_ photo: PhotoItem) -> some View {
        switch photo.compressionState {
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

// MARK: - Bottom Bar

/// The bar under the list. It reads the stored selection size, so a progress
/// change can update the phase without walking all the rows again.
private struct PhotoCompressionBottomBar: View {
    let viewModel: PhotoCompressionViewModel
    @Binding var showCompressConfirm: Bool

    /// Copy-only batches have one step, so "Step 1 of 2" would mislead.
    private var phaseText: String {
        if !viewModel.deleteOriginals, case .savingCopies(let done, let total) = viewModel.phase {
            return L10n.format("Saving copy %lld of %lld", min(done + 1, total), total)
        }
        return ReplaceOriginalsNotice.phaseText(viewModel.phase)
    }

    var body: some View {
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
                        ForEach(PhotoCompressionPreset.presets) { preset in
                            Button {
                                viewModel.setPresetForSelected(preset)
                            } label: {
                                Text(preset.label)
                                Text(preset.description)
                            }
                        }
                        Section("Max File Size") {
                            ForEach(PhotoCompressionPreset.maxSizeChoicesMB, id: \.self) { mb in
                                Button(PhotoCompressionPreset.maxSize(megabytes: mb).label) {
                                    viewModel.setMaxSizeForSelected(megabytes: mb)
                                }
                            }
                        }
                    } label: {
                        Text(viewModel.deleteOriginals
                             ? L10n.format("Quality: %@",
                                           viewModel.selectedPreset?.label ?? L10n.string("Mixed"))
                             : L10n.format("Quality: %@ · keep originals",
                                           viewModel.selectedPreset?.label ?? L10n.string("Mixed")))
                            .font(.caption.bold())
                            .frame(minHeight: 32)
                    }
                    .accessibilityLabel("Quality for selected items")
                }
            }

            Spacer()

            if viewModel.isCompressing {
                HStack(spacing: Spacing.md) {
                    ProgressView()
                    Text(phaseText)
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
