import SwiftUI
import SwiftData

struct VideoItem: Identifiable {
    let id: String
    let asset: AssetSummary
    var compressionState: CompressionState = .waiting
    var selectedPreset: CompressionPreset = CompressionPreset.presets[0]
}

/// The list bookkeeping of the Video Compression screen as pure functions, so
/// the main-actor view model only stores their results and a test can pin each
/// one without a view. The enum has no actor isolation, so none of this is
/// bound to the main actor.
enum VideoListLayout {
    /// Only the first rows enter one after another. A row's delay used to grow
    /// with its index, and a row far down the list waited seconds to settle.
    static let staggeredRowCount = 12
    static let staggerStep = 0.03

    /// The entrance delay of the row at `row` (0 is the first row on screen).
    static func staggerDelay(forRow row: Int) -> Double {
        guard row >= 0, row < staggeredRowCount else { return 0 }
        return Double(row) * staggerStep
    }

    /// The ids of `items` in `order`: the same order the screen has always
    /// shown (`MediaSortOrder.sorted` is stable, so ties keep the library
    /// order). An id that appears twice is listed once, at its first place,
    /// because a list cannot show two rows with one identity.
    static func sortedIds(_ items: [VideoItem], by order: MediaSortOrder) -> [String] {
        var seen = Set<String>()
        seen.reserveCapacity(items.count)
        var ids: [String] = []
        ids.reserveCapacity(items.count)
        for item in order.sorted(items, asset: \.asset) where !seen.contains(item.id) {
            seen.insert(item.id)
            ids.append(item.id)
        }
        return ids
    }

    /// Where each id sits in `items`. The first row wins for a repeated id;
    /// `Dictionary(uniqueKeysWithValues:)` would trap on it.
    static func indexById(_ items: [VideoItem]) -> [String: Int] {
        var map: [String: Int] = [:]
        map.reserveCapacity(items.count)
        for (index, item) in items.enumerated() where map[item.id] == nil {
            map[item.id] = index
        }
        return map
    }

    /// Where each id sits in a sorted id list.
    static func positionById(_ sortedIds: [String]) -> [String: Int] {
        var map: [String: Int] = [:]
        map.reserveCapacity(sortedIds.count)
        for (position, id) in sortedIds.enumerated() where map[id] == nil {
            map[id] = position
        }
        return map
    }

    /// The bytes of the selected rows, and their quality when every selected
    /// row has the same one (nil when mixed, or when nothing is selected).
    static func selectionSummary(
        of items: [VideoItem],
        selectedIds: Set<String>
    ) -> (size: Int64, preset: CompressionPreset?) {
        var size: Int64 = 0
        var shared: CompressionPreset?
        var isMixed = false
        var isFirst = true
        for item in items where selectedIds.contains(item.id) {
            size += item.asset.fileSize
            if isFirst {
                shared = item.selectedPreset
                isFirst = false
            } else if shared?.id != item.selectedPreset.id {
                isMixed = true
            }
        }
        return (size, isMixed ? nil : shared)
    }
}

@Observable
@MainActor
final class VideoCompressionViewModel {
    /// Every row, in the order the library listed them. This is the one copy of
    /// the rows: the screen reads a row through `item(id:)`, so it can never
    /// show a stale one.
    ///
    /// A change that adds, removes or replaces rows rebuilds the list layout
    /// (`rebuildLayout`). A change that only edits a row (a progress tick, a
    /// quality pick) must go through `editInPlace`, which skips the rebuild.
    var videos: [VideoItem] = [] {
        didSet { if !isEditingInPlace { rebuildLayout() } }
    }
    var isLoading = true
    private(set) var hasLoadedVideos = false
    var selectedIds: Set<String> = [] {
        didSet {
            if hasLoadedVideos { SavedScanStore.saveSelection(selectedIds, name: Self.savedName) }
            refreshSelectionSummary()
        }
    }
    /// Checked videos survive a quit (Settings > Clear Saved Scans removes them).
    static let savedName = "videoCompression"
    var isCompressing = false
    var errorMessage: String?
    /// Per-batch outcome counts, set once the loop finishes so the view can
    /// show a single summary / success haptic (COMP-09, COMP-11).
    var batchSummary: CompressionBatchSummary?
    private(set) var isCancelled = false
    /// Which step of the replace batch is running, for the bottom bar.
    private(set) var phase: ReplacePhase = .idle
    /// Saved copies whose originals are still in the library (the user tapped
    /// "Don't Allow"). The view offers Try Again / Remove Copies.
    /// `OriginalsCommit.commit` already settles them as kept-both in the journal.
    var keptOriginals: [PendingOriginal] = []
    /// The batch mutation loop, owned by the VM so leaving the screen can
    /// cancel it instead of orphaning the mutation loop (COMP-08).
    private var batchTask: Task<Void, Never>?

    var defaultPresetId: String {
        get { AppPreferences.defaultCompressionPresetID() }
        set { AppPreferences.saveDefaultCompressionPresetID(newValue) }
    }

    private let photoService = PhotoLibraryService.shared
    private let compressionService: VideoCompressionService

    init() {
        compressionService = VideoCompressionService(photoService: photoService)
    }

    var defaultPreset: CompressionPreset {
        CompressionPreset.presets.first { $0.id == defaultPresetId } ?? CompressionPreset.presets[0]
    }

    /// List order. Largest first was the only order before, so it stays the default.
    var sortOrder: MediaSortOrder = .largest {
        didSet { if sortOrder != oldValue { rebuildLayout() } }
    }
    static let sortOptions: [MediaSortOrder] = [.largest, .newest, .oldest, .longest]

    // MARK: - List layout
    //
    // Everything below is derived from `videos`, `sortOrder` and `selectedIds`
    // and rebuilt by `rebuildLayout` / `refreshSelectionSummary` when one of
    // them changes in structure. None of it changes on a progress tick, and
    // the sort keys (size, date, duration) never change for a row, so a tick
    // costs no sort, no dictionary and no pass over the list.
    //
    // These are separate observed properties on purpose: a view that reads
    // only these is not invalidated by a tick, which mutates `videos`. The rows
    // read `videos` (through `item(id:)`), so a tick redraws the rows that
    // are on screen and nothing else.

    /// Row ids in display order, one entry per distinct id.
    private(set) var sortedIds: [String] = []
    /// The assets in `sortedIds` order, for the preview pager. A stored array,
    /// so the pager can read it on every render without building one.
    private(set) var sortedAssets: [AssetSummary] = []
    /// `videos.count`.
    private(set) var videoCount = 0
    /// The size of every row together.
    private(set) var totalBytes: Int64 = 0
    /// The size of the selected rows together.
    private(set) var selectedSize: Int64 = 0
    /// The shared quality of the selection, or nil when it is mixed or empty.
    private(set) var selectedPreset: CompressionPreset?

    /// Row index in `videos` by id, and display position by id. Plain caches
    /// the screen never observes, always rebuilt together with `sortedIds`.
    @ObservationIgnored private var rowIndexById: [String: Int] = [:]
    @ObservationIgnored private var sortedPositionById: [String: Int] = [:]
    @ObservationIgnored private var isEditingInPlace = false
    @ObservationIgnored private var fetchOrder = ListFetchOrder()

    /// Rebuilds the display order and everything derived from the row list.
    /// O(n log n); runs when rows are added, removed or replaced, or the sort
    /// order changes, never for an edit to one row.
    private func rebuildLayout() {
        let ids = VideoListLayout.sortedIds(videos, by: sortOrder)
        let index = VideoListLayout.indexById(videos)
        var assets: [AssetSummary] = []
        assets.reserveCapacity(ids.count)
        for id in ids {
            if let row = index[id] { assets.append(videos[row].asset) }
        }
        var bytes: Int64 = 0
        for item in videos { bytes += item.asset.fileSize }

        rowIndexById = index
        sortedPositionById = VideoListLayout.positionById(ids)
        // Assign only what changed, so a view that reads one of these is not
        // redrawn by a rebuild that left it alone.
        if ids != sortedIds { sortedIds = ids }
        if assets != sortedAssets { sortedAssets = assets }
        if videos.count != videoCount { videoCount = videos.count }
        if bytes != totalBytes { totalBytes = bytes }
        refreshSelectionSummary()
    }

    /// Recomputes the selection's size and shared quality. O(n); runs when the
    /// selection, a row's quality or the row list changes.
    private func refreshSelectionSummary() {
        let summary = VideoListLayout.selectionSummary(of: videos, selectedIds: selectedIds)
        if summary.size != selectedSize { selectedSize = summary.size }
        if summary.preset?.id != selectedPreset?.id { selectedPreset = summary.preset }
    }

    /// Edits rows without changing which rows exist or where they sit, so the
    /// layout is not rebuilt. `body` must not add, remove or reorder rows, and
    /// must not change an asset.
    @discardableResult
    private func editInPlace<Output>(_ body: (inout [VideoItem]) -> Output) -> Output {
        isEditingInPlace = true
        defer { isEditingInPlace = false }
        return body(&videos)
    }

    /// The row with `id`, read from `videos` so it is always current. O(1).
    func item(id: String) -> VideoItem? {
        rowIndex(of: id).map { videos[$0] }
    }

    /// Where the row with `id` is shown (0 is the first). O(1).
    func sortedPosition(of id: String) -> Int? {
        sortedPositionById[id]
    }

    /// The index in `videos`. The cached index is checked against the row, and
    /// a miss falls back to a search, so a stale cache can only cost time.
    private func rowIndex(of id: String) -> Int? {
        if let index = rowIndexById[id], videos.indices.contains(index), videos[index].id == id {
            return index
        }
        return videos.firstIndex { $0.id == id }
    }

    /// Drops rows that left the library, and any fetch that still lists them.
    private func removeRows(_ ids: Set<String>) {
        fetchOrder.rowsChanged()
        videos.removeAll { ids.contains($0.id) }
    }

    /// Sets the compression state of the row at `index` in `videos`. O(1), with
    /// no sort: this is the progress tick.
    func setCompressionState(_ state: CompressionState, at index: Int) {
        guard videos.indices.contains(index) else { return }
        editInPlace { $0[index].compressionState = state }
    }

    func loadIfNeeded(modelContext: ModelContext) async {
        guard !hasLoadedVideos else { return }
        await load(modelContext: modelContext)
    }

    func load(
        modelContext: ModelContext,
        fetchVideos: @MainActor () async -> [AssetSummary] = { await PhotoLibraryService.shared.fetchAssetsByMediaType(.video) }
    ) async {
        isLoading = true
        errorMessage = nil
        let fetch = fetchOrder.begin()
        let fetched = await candidateVideos(presets: [:], modelContext: modelContext, fetchVideos: fetchVideos)
        // A batch or a delete may have started, or finished, while the fetch waited.
        if !isCompressing, !isDeleting, fetchOrder.accept(fetch) {
            videos = fetched
            await restoreSelectionAfterFetch()
        }
        isLoading = false
    }

    func restoreSelectionAfterFetch(
        read: @MainActor (String) async -> Set<String> = SavedScanStore.selection(name:)
    ) async {
        await SavedScanStore.restoreFirstSelection(name: Self.savedName, pending: { !hasLoadedVideos },
                                                   listed: { videos.map(\.id) }, read: read) { picks in
            selectedIds = picks
            hasLoadedVideos = true
        }
    }

    /// Re-fetch without flipping `isLoading`, so existing content stays under the pull-to-refresh spinner.
    func refresh(
        modelContext: ModelContext,
        fetchVideos: @MainActor () async -> [AssetSummary] = { await PhotoLibraryService.shared.fetchAssetsByMediaType(.video) }
    ) async {
        // Don't replace `videos` out from under an in-flight compression loop —
        // its per-id index lookups would miss and savings/records would be lost.
        guard !isCompressing else { return }
        errorMessage = nil
        // Per-row quality picks survive a refresh.
        let presets = Dictionary(videos.map { ($0.id, $0.selectedPreset) }, uniquingKeysWith: { first, _ in first })
        let fetch = fetchOrder.begin()
        let fetched = await candidateVideos(presets: presets, modelContext: modelContext, fetchVideos: fetchVideos)
        // A batch or a delete may have started, or finished, while the fetch waited.
        guard !isCompressing, !isDeleting, fetchOrder.accept(fetch) else { return }
        videos = fetched
        hasLoadedVideos = true
    }

    /// The library's videos, minus the copies this app made. Without that
    /// exclusion a saved copy (the replacement that survived a swap) is listed
    /// as a candidate and can be re-encoded, stranding yet another duplicate —
    /// the photo stack has always excluded them via `savedCopyIds`.
    func candidateVideos(
        presets: [String: CompressionPreset],
        modelContext: ModelContext,
        fetchVideos: @MainActor () async -> [AssetSummary] = { await PhotoLibraryService.shared.fetchAssetsByMediaType(.video) }
    ) async -> [VideoItem] {
        let videoAssets = await fetchVideos()
        // A compression can journal a saved copy while the library fetch waits.
        let savedCopyIds = CompressionJournal.savedCopyIds(modelContext: modelContext)
        // Read once. `defaultPreset` reads a preference and rebuilds the
        // localized presets, which cost one lookup per video when it sat inside
        // the per-video `??` below.
        let fallbackPreset = defaultPreset
        var items: [VideoItem] = []
        items.reserveCapacity(videoAssets.count)
        for asset in videoAssets where !savedCopyIds.contains(asset.id) {
            items.append(VideoItem(id: asset.id, asset: asset, selectedPreset: presets[asset.id] ?? fallbackPreset))
        }
        return items
    }

    func toggleSelection(_ id: String) {
        selectedIds.toggle(id)
    }

    var allSelected: Bool {
        videoCount > 0 && selectedIds.count == videoCount
    }

    func selectAll() {
        selectedIds = Set(videos.map(\.id))
    }

    func deselectAll() {
        selectedIds.removeAll()
    }

    /// The bottom-bar quality picker: one choice for every selected video.
    func setPresetForSelected(_ preset: CompressionPreset) {
        // One in-place pass: a rebuild per changed row would be quadratic.
        editInPlace { items in
            for index in items.indices where selectedIds.contains(items[index].id) {
                items[index].selectedPreset = preset
            }
        }
        refreshSelectionSummary()
    }

    func setPreset(_ preset: CompressionPreset, for videoId: String) {
        guard let index = rowIndex(of: videoId) else { return }
        editInPlace { $0[index].selectedPreset = preset }
        if selectedIds.contains(videoId) { refreshSelectionSummary() }
    }

    func estimateSize(for video: VideoItem) -> Int64 {
        // Synchronous estimation based on bitrate * duration (D8: keyed off
        // the EFFECTIVE preset — a 720p source with the default 1080p preset
        // selected exports at 720p, so estimating at 1080p's bitrate showed
        // ~2× the real result).
        let effective = VideoCompressionService.effectivePreset(for: video.asset, selected: video.selectedPreset)
        return (effective.estimatedBitrate / 8) * Int64(max(video.asset.duration, 1))
    }

    var insufficientDiskSpace = false
    var isDeleting = false

    /// Deletes a single video (used by the per-row trash button and the
    /// in-preview Delete action).
    /// `freedBytes` overrides the size counted as freed, for a trim that keeps a clip.
    func deleteVideo(id: String, freedBytes: Int64? = nil) async -> Bool {
        guard !isDeleting, !isCompressing else { return !videos.contains(where: { $0.id == id }) }
        errorMessage = nil
        isDeleting = true
        defer { isDeleting = false }
        // Same shared pipeline as every other cleanup tool's delete: one ledger
        // row for what really left the library, and a partial failure reconciled
        // instead of silently swallowed.
        let size = freedBytes ?? videos.first(where: { $0.id == id })?.asset.fileSize ?? 0
        let outcome = await CleanupDeletion.delete(
            requestedIds: [id],
            kind: .videoCompression,
            sizeById: [id: size],
            apply: { removed in
                removeRows(removed)
                selectedIds.subtract(removed)
            }
        )
        errorMessage = outcome.errorMessage
        return !videos.contains(where: { $0.id == id })
    }

    /// Starts the batch on a VM-owned task so the screen can cancel it on
    /// disappear (COMP-08). Idempotent while a batch is running. Blocked while
    /// a single-item delete is in flight: `deleteVideo` mutates `videos` after
    /// its await, which would shift rows under the batch's fixed `indexById`.
    func startBatchCompression(modelContext: ModelContext) {
        guard batchTask == nil, !isDeleting else { return }
        batchTask = Task { [weak self] in
            await self?.compressSelected(modelContext: modelContext)
            self?.batchTask = nil
        }
    }

    /// Requests cancellation of the running batch: sets the flag the loop
    /// checks and cancels the VM-owned task (which also stops any in-flight
    /// save in the services). Copies already saved still go to the one
    /// delete-originals commit.
    func cancelCompression() {
        isCancelled = true
        batchTask?.cancel()
    }

    /// "Try Again" on the Originals Kept alert: one more delete commit.
    /// Clears `keptOriginals` synchronously so the alert does not re-present.
    func retryRemovingOriginals() {
        let items = keptOriginals
        keptOriginals = []
        guard !items.isEmpty else { return }
        isCompressing = true
        Task {
            let outcome = await OriginalsCommit.commit(items) { phase = $0 }
            applyOriginalRetry(outcome)
        }
    }

    func applyOriginalRetry(
        _ outcome: OriginalsCommit.Outcome,
        success: () -> Void = { HapticHelper.notification(.success) }
    ) {
        let done = Set(outcome.committed.map(\.assetId))
        removeRows(done)
        selectedIds.subtract(done)
        isCompressing = false
        keptOriginals = outcome.kept
        let feedback = editInPlace { items in
            outcome.updateRetryFeedback(in: &items, state: \.compressionState, error: &errorMessage)
        }
        if feedback { success() }
    }

    /// "Remove Copies" on the Originals Kept alert: the originals stay, the
    /// new copies go.
    func removeCopies() {
        let items = keptOriginals
        keptOriginals = []
        guard !items.isEmpty else { return }
        isCompressing = true
        Task {
            let outcome = await OriginalsCommit.removeCopies(items)
            applyRemovedCopies(outcome, to: items)
            isCompressing = false
        }
    }

    func applyRemovedCopies(_ outcome: OriginalsCommit.CopiesOutcome, to attempted: [PendingOriginal]) {
        if !outcome.allCopiesRemoved { errorMessage = OriginalsCommit.copiesKeptMessage }
        let completed = Set(outcome.completed.map(\.assetId))
        removeRows(completed)
        selectedIds.subtract(completed)
        editInPlace { items in
            outcome.updateRemainingRows(&items, attempted: attempted, state: \.compressionState)
        }
        keptOriginals = outcome.kept
    }

    func compressSelected(modelContext: ModelContext) async {
        // `!isDeleting`: a single-item delete may be past its guard and about
        // to mutate `videos` — starting the batch now would hand it an
        // `indexById` its own trailing `removeAll` (plus the delete's) invalidates.
        guard !selectedIds.isEmpty, !isCompressing, !isDeleting else { return }
        errorMessage = nil
        batchSummary = nil

        insufficientDiskSpace = false
        let totalSelectedSize = selectedSize
        if let freeSpace = try? URL(fileURLWithPath: NSHomeDirectory())
            .resourceValues(forKeys: [.volumeAvailableCapacityForImportantUsageKey])
            .volumeAvailableCapacityForImportantUsage,
           freeSpace < Int64(Double(totalSelectedSize) * 2.0) {
            insufficientDiskSpace = true
            return
        }

        isCompressing = true
        isCancelled = false

        let previouslyCompletedIds = await CompressionBatchRunner.previouslyCompletedIDs(modelContext: modelContext) {
            await photoService.existingIds($0)
        }

        // COMP-12: deterministic batch order (descending file size, id tiebreak)
        // instead of nondeterministic Set iteration. Fixed by size: it does not
        // follow the on-screen sort, which the user can change.
        // Owned by CompressionBatchRunner.run; the VM only builds the inputs.
        // Idempotent overwrite: PhotoKit identifiers are unique, so a
        // repeated id (shouldn't happen) just re-records the same size
        // instead of trapping the scan.
        let fileSizes = videos.reduce(into: [String: Int64]()) { $0[$1.id] = $1.asset.fileSize }

        // O(1) row lookup for the batch: per-item delete is a no-op while
        // `isCompressing`, and `load()` / `refresh()` drop a fetch that lands
        // during it, so no structural mutation can reorder rows mid-batch and
        // these indices stay valid until the terminal removeAll below.
        let indexById = rowIndexById

        let handlers = CompressionBatchRunner.Handlers(
            setState: { [weak self] index, state in
                self?.setCompressionState(state, at: index)
            },
            setPhase: { [weak self] phase in
                self?.phase = phase
            }
        )

        let isSizeUnknown: @MainActor @Sendable (Error) -> Bool = { error in
            guard let compressionError = error as? CompressionError else { return false }
            if case .sizeUnknown = compressionError { return true }
            return false
        }

        let result = await CompressionBatchRunner.run(
            title: L10n.string("Compressing Videos"),
            selected: selectedIds,
            fileSizes: fileSizes,
            indexById: indexById,
            alreadyCompletedIds: previouslyCompletedIds,
            isCancelled: { [weak self] in self?.isCancelled ?? true },
            isSizeUnknown: isSizeUnknown,
            modelContext: modelContext,
            handlers: handlers,
            execute: { [weak self] id, index, report in
                guard let self else { throw CancellationError() }
                guard let item = self.item(id: id) else { throw CompressionError.assetNotFound }
                // Captured before the await so the failure audit trail below stays
                // accurate even if the row vanishes from `videos` mid-export.
                let originalSize = item.asset.fileSize
                // COMP-10: never export with a preset larger than the source.
                let preset = VideoCompressionService.effectivePreset(
                    for: item.asset,
                    selected: item.selectedPreset
                )
                // D1: journal the swap BEFORE it starts, so a crash mid-swap is
                // recoverable on next load instead of leaving a permanent duplicate.
                // Throws when the pending row is not durable — that aborts this
                // item before any library write (no journal, no swap).
                let swap = try CompressionSwap(
                    mediaType: .video,
                    assetId: id,
                    originalSize: originalSize,
                    // D15: history rows show the clean preset id ("1080p"),
                    // matching the photo stack and the tests, instead of the raw
                    // AVFoundation constant.
                    exportPreset: preset.id,
                    deletesOriginal: true,
                    modelContext: modelContext
                )
                do {
                    let compressResult = try await self.compressionService.compressVideo(
                        assetId: id,
                        preset: preset,
                        // D1: the library write is about to start — from here a crash
                        // could strand a copy whose id the journal never learned.
                        onSaveWillCommit: {
                            swap.markSaveAttempted()
                        },
                        // D1: the replacement id lands in the journal the moment the
                        // save commits — the earliest crash point that can strand a copy.
                        onReplacementSaved: { replacementId, compressedSize in
                            swap.recordReplacement(id: replacementId, size: compressedSize)
                        },
                        onProgress: { progress in
                            report(progress)
                        }
                    )

                    if compressResult.skipped {
                        // COMP-04: no-savings items stay in the list with an
                        // explanation instead of silently vanishing.
                        swap.finalizeSkipped()
                        self.setCompressionState(.keptOriginal(reason: L10n.string("No savings — kept original")), at: index)
                        return .skipped
                    }

                    // Step 1 done. The original stays until the runner's single
                    // delete commit, which finalizes this journal row.
                    return .saved(PendingOriginal(
                        assetId: id,
                        originalSize: compressResult.originalSize,
                        compressedSize: compressResult.compressedSize,
                        swap: swap
                    ))
                } catch {
                    if self.isCancelled || error is CancellationError || CompressionSession.isInterrupted {
                        // A user cancel stops the loop; a background pause ends this
                        // item, and the runner runs it again once the app is back.
                        // Neither is a failure: History must not render a red badge
                        // for something that was not tried to the end.
                        await swap.markSkipped()
                        throw error
                    }
                    if let compressionError = error as? CompressionError,
                       case .sizeUnknown = compressionError {
                        // COMP-07: iCloud-only / unknown size — leave the original
                        // alone. An intentional skip, not a failure.
                        await swap.markSkipped()
                        throw error
                    }
                    await swap.markFailed()
                    throw error
                }
            }
        )
        let successfulIds = result.successfulIds
        let completedCount = result.summary.completed
        let failedCount = result.summary.failed
        let skippedCount = result.summary.skipped

        // COMP-04: remove only successfully compressed (and deleted) items;
        // skipped ones stay so the user can see why they were left alone.
        removeRows(successfulIds)
        // An id whose row vanished has nothing left to select, and leaving it in
        // the set made the toolbar claim more selected items than the list shows
        // and retried it on every batch.
        selectedIds.subtract(successfulIds.union(result.idsWithoutRow))
        keptOriginals = result.kept
        isCompressing = false
        batchSummary = CompressionBatchSummary(
            completed: completedCount,
            failed: failedCount,
            skipped: skippedCount,
            cancelled: isCancelled
        )

        // COMP-11: one aggregated summary after the batch instead of an alert
        // popping per item mid-loop.
        if let message = CompressionBatchRunner.failureSummary(completed: completedCount, failed: failedCount) {
            errorMessage = message
        }
    }
}
