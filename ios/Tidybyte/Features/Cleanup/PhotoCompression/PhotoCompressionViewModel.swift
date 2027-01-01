import SwiftUI
import SwiftData

enum PhotoCompressionSortOrder: String, CaseIterable, Identifiable {
    case recentlyAdded, dateTaken, largestFirst
    var id: String { rawValue }
    var label: LocalizedStringKey {
        switch self {
        case .recentlyAdded: "Recently Added"
        case .dateTaken: "Date Taken"
        case .largestFirst: "Largest First"
        }
    }

    /// Ids in display order. `libraryOrder` is the PhotoKit fetch order
    /// (oldest added first), which the Photos app also uses.
    nonisolated static func ordered(_ assets: [AssetSummary], by order: Self) -> [String] {
        switch order {
        case .recentlyAdded:
            return assets.reversed().map(\.id)
        case .dateTaken:
            return assets.enumerated().sorted {
                let a = $0.element.creationDate ?? .distantPast, b = $1.element.creationDate ?? .distantPast
                return a != b ? a > b : $0.offset > $1.offset
            }.map(\.element.id)
        case .largestFirst:
            // Equal sizes keep library order. `sorted` is stable in practice but
            // does not promise it, and removing rows without a new sort relies on it.
            return assets.enumerated().sorted {
                $0.element.fileSize != $1.element.fileSize ? $0.element.fileSize > $1.element.fileSize : $0.offset < $1.offset
            }.map(\.element.id)
        }
    }
}

struct PhotoItem: Identifiable {
    let id: String
    let asset: AssetSummary
    var compressionState: CompressionState = .waiting
    var selectedPreset: PhotoCompressionPreset = PhotoCompressionPreset.presets[0]
}

/// The list bookkeeping of the Photo Compression screen as pure functions, so
/// the order, the row lookup and the entrance stagger can be tested without a
/// view model or a library.
enum PhotoCompressionListLogic {
    /// Only the first rows slide in one after another. A row further down is
    /// created when the user scrolls to it, and a delay by position made it wait.
    static let staggeredRowCount = 10
    static let staggerStep = 0.03

    /// Ids in display order, each id once. `assets` is the list in library
    /// order. A repeated id keeps its first place: a row id must be unique, and
    /// a dictionary built from the ids must never trap on a repeat.
    nonisolated static func displayIds(of assets: [AssetSummary], by order: PhotoCompressionSortOrder) -> [String] {
        var seen = Set<String>(minimumCapacity: assets.count)
        return PhotoCompressionSortOrder.ordered(assets, by: order).filter { seen.insert($0).inserted }
    }

    /// Removing rows never reorders the rest, so the order after a removal is
    /// the old order without them (no new sort).
    nonisolated static func removing(_ ids: Set<String>, from order: [String]) -> [String] {
        ids.isEmpty ? order : order.filter { !ids.contains($0) }
    }

    /// Position of each id in `ids`. The first of a repeated id wins.
    nonisolated static func indexByFirstId(_ ids: [String]) -> [String: Int] {
        var index = [String: Int](minimumCapacity: ids.count)
        for (offset, id) in ids.enumerated() where index[id] == nil {
            index[id] = offset
        }
        return index
    }

    /// The row's place among the leading rows, or nil for any row further down.
    nonisolated static func leadingRank(of id: String, in order: [String]) -> Int? {
        order.prefix(staggeredRowCount).firstIndex(of: id)
    }

    /// Entrance delay in seconds. Rows past the leading ones have none.
    /// `fadeSlideIn` already skips the delay under Reduce Motion.
    nonisolated static func staggerDelay(rank: Int?) -> Double {
        guard let rank, rank >= 0, rank < staggeredRowCount else { return 0 }
        return Double(rank) * staggerStep
    }
}

@Observable
@MainActor
final class PhotoCompressionViewModel {
    /// Every row in library order. The default assignment path rebuilds the
    /// derived state even for same-sized replacements. Preset and progress
    /// edits go through `editRows` and leave that state alone.
    var photos: [PhotoItem] = [] {
        didSet {
            if !isEditingRows {
                rebuildDisplayOrder()
                refreshSelectedSize()
            }
        }
    }
    var isLoading = true
    private(set) var hasLoadedPhotos = false
    var selectedIds: Set<String> = [] {
        didSet {
            if selectedIds != oldValue { refreshSelectedSize() }
            if hasLoadedPhotos { SavedScanStore.saveSelection(selectedIds, name: Self.savedName) }
        }
    }
    /// Checked photos survive a quit (Settings > Clear Saved Scans removes them).
    static let savedName = "photoCompression"
    var isCompressing = false
    var errorMessage: String?
    var insufficientDiskSpace = false
    var isDeleting = false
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
    /// Real encoded sizes from "Check Sizes", keyed by `sizeKey`.
    private(set) var measuredSizes: [String: Int64] = [:]
    private(set) var isMeasuring = false

    /// Off: save the new copies and keep the originals (no iOS delete prompt).
    var deleteOriginals = AppPreferences.deletePhotoOriginalsAfterCompression() {
        didSet { AppPreferences.saveDeletePhotoOriginalsAfterCompression(deleteOriginals) }
    }

    var sortOrder: PhotoCompressionSortOrder = PhotoCompressionSortOrder(
        rawValue: UserDefaults.standard.string(forKey: AppPreferences.Key.photoCompressionSortOrder) ?? ""
    ) ?? .recentlyAdded {
        didSet {
            UserDefaults.standard.set(sortOrder.rawValue, forKey: AppPreferences.Key.photoCompressionSortOrder)
            rebuildDisplayOrder()
        }
    }
    /// The batch mutation loop, owned by the VM so leaving the screen can
    /// cancel it instead of orphaning the mutation loop (COMP-08).
    private var batchTask: Task<Void, Never>?
    /// The "Check Sizes" encode loop, cancelled with the screen.
    private var measureTask: Task<Void, Never>?

    var defaultPresetId: String {
        get { AppPreferences.defaultPhotoCompressionPresetID() }
        set { AppPreferences.saveDefaultPhotoCompressionPresetID(newValue) }
    }

    private let photoService = PhotoLibraryService.shared
    private let compressionService: PhotoCompressionService

    init() {
        compressionService = PhotoCompressionService(photoService: photoService)
    }

    var defaultPreset: PhotoCompressionPreset {
        PhotoCompressionPreset.presets.first { $0.id == defaultPresetId } ?? PhotoCompressionPreset.presets[0]
    }

    /// Ids in display order, each once. Stored, and replaced only when the list
    /// or `sortOrder` changes (see `photos`), so the screen reads it without a
    /// pass over the library. The rows read their item by id (`item(id:)`),
    /// which is why a row edit can never show a stale copy.
    private(set) var sortedIds: [String] = []
    /// How many rows the list has. The screen reads this instead of `photos`,
    /// so a progress tick (a write to `photos`) does not redraw the whole screen.
    private(set) var listedCount = 0
    /// Row position in `photos` by id, for O(1) lookups. Always checked against
    /// the row before use (`rowIndex(of:)`).
    @ObservationIgnored private var rowIndexById: [String: Int] = [:]
    /// The assets in display order for the preview, built on first use.
    @ObservationIgnored private var cachedDisplayAssets: [AssetSummary]?

    /// Rebuilds the order and the lookup from `photos`: one sort. Called when
    /// the ids or `sortOrder` change, never for a row edit.
    private func rebuildDisplayOrder() {
        listedCount = photos.count
        sortedIds = PhotoCompressionListLogic.displayIds(of: photos.map(\.asset), by: sortOrder)
        rowIndexById = PhotoCompressionListLogic.indexByFirstId(photos.map(\.id))
        cachedDisplayAssets = nil
    }

    @ObservationIgnored private var isEditingRows = false

    /// Mutates only presets or compression state, leaving assets and order
    /// untouched. `removePhotos` bypasses the rebuild the same way, but refreshes
    /// the derived state itself so it can preserve the existing order.
    @discardableResult
    private func editRows<Result>(_ body: (inout [PhotoItem]) -> Result) -> Result {
        isEditingRows = true
        defer { isEditingRows = false }
        return body(&photos)
    }

    func setCompressionState(_ state: CompressionState, at index: Int) {
        guard photos.indices.contains(index) else { return }
        editRows { $0[index].compressionState = state }
    }

    /// Where the row with this id is in `photos`. The map is only a hint: a row
    /// that moved (a direct assignment) falls back to a scan.
    private func rowIndex(of id: String) -> Int? {
        if let index = rowIndexById[id], photos.indices.contains(index), photos[index].id == id {
            return index
        }
        return photos.firstIndex { $0.id == id }
    }

    /// The current row for this id, read from `photos` on every call.
    func item(id: String) -> PhotoItem? {
        rowIndex(of: id).map { photos[$0] }
    }

    /// The assets in display order, for the preview pager. Cached until the
    /// list changes; a row edit does not touch it (assets never change).
    var displayAssets: [AssetSummary] {
        let order = sortedIds
        if let cached = cachedDisplayAssets { return cached }
        let built = order.compactMap { id in rowIndex(of: id).map { photos[$0].asset } }
        cachedDisplayAssets = built
        return built
    }

    /// Entrance delay for a row (only the first few rows are staggered).
    func staggerDelay(for id: String) -> Double {
        PhotoCompressionListLogic.staggerDelay(
            rank: PhotoCompressionListLogic.leadingRank(of: id, in: sortedIds))
    }

    /// Stored separately so the bottom bar neither observes row progress nor
    /// sums all rows again when the batch phase changes.
    private(set) var selectedSize: Int64 = 0

    private func refreshSelectedSize() {
        let bytes = selectedIds.isEmpty ? 0 :
            photos.totalFileSize(selectedIds: selectedIds, idOf: \.id, sizeOf: { $0.asset.fileSize })
        if bytes != selectedSize { selectedSize = bytes }
    }

    /// Every eligible photo from the last fetch; `photos` is this list after
    /// the candidate filter.
    private var allPhotoAssets: [AssetSummary] = []
    @ObservationIgnored private var fetchOrder = ListFetchOrder()
    /// New copies this tool (or video / Live Photo conversion) already made.
    /// Compressing a copy again only loses quality, so they are never listed.
    private var compressedCopyIds: Set<String> = []

    /// Off: only photos over 2 MB that are not HEIC (the ones that shrink).
    var showAllPhotos = false {
        didSet { applyFilter() }
    }

    /// True when the candidate filter hides photos that exist. Set in
    /// `applyFilter`, so a render never re-scans the whole library.
    private(set) var filterHidesPhotos = false
    /// How many photos the "show all" list would hold. Counted once per fetch,
    /// then kept current by `removePhotos`.
    private var eligibleCount = 0

    func loadIfNeeded(modelContext: ModelContext) async {
        guard !hasLoadedPhotos else { return }
        isLoading = true
        errorMessage = nil
        await fetch(modelContext: modelContext)
        isLoading = false
    }

    /// Re-fetch without flipping `isLoading`, so existing content stays under the pull-to-refresh spinner.
    func refresh(
        modelContext: ModelContext,
        fetchPhotos: @MainActor () async -> [AssetSummary] = { await PhotoLibraryService.shared.fetchAllPhotos(sortByCreationDate: false) }
    ) async {
        // Don't replace `photos` out from under an in-flight compression loop —
        // its per-id index lookups would miss and savings/records would be lost.
        guard !isCompressing else { return }
        errorMessage = nil
        await fetch(modelContext: modelContext, fetchPhotos: fetchPhotos)
    }

    // Library (date added) order: `sortOrder` derives every display order from it.
    private func fetch(
        modelContext: ModelContext,
        fetchPhotos: @MainActor () async -> [AssetSummary] = { await PhotoLibraryService.shared.fetchAllPhotos(sortByCreationDate: false) }
    ) async {
        let fetch = fetchOrder.begin()
        let fetched = await fetchPhotos()
        // A batch or a delete may have started, or finished, while the fetch waited.
        guard !isCompressing, !isDeleting, fetchOrder.accept(fetch) else { return }
        // Read after the wait: a compression can journal a copy meanwhile.
        compressedCopyIds = CompressionJournal.savedCopyIds(modelContext: modelContext)
        allPhotoAssets = fetched
        eligibleCount = PhotoCompressionPolicy.candidateCount(in: allPhotoAssets, excluding: compressedCopyIds, showAll: true)
        applyFilter()
        await restoreSelectionAfterFetch()
    }

    func restoreSelectionAfterFetch(
        read: @MainActor (String) async -> Set<String> = SavedScanStore.selection(name:)
    ) async {
        await SavedScanStore.restoreFirstSelection(name: Self.savedName, pending: { !hasLoadedPhotos },
                                                   listed: { photos.map(\.id) }, read: read) { picks in
            selectedIds = picks
            hasLoadedPhotos = true
        }
    }

    /// Drops photos that left the library (deleted, or replaced by a copy)
    /// from the list AND from the last fetch, so toggling the filter can
    /// never bring a deleted original back.
    func removePhotos(_ ids: Set<String>) {
        fetchOrder.rowsChanged()
        guard !ids.isEmpty else { return }
        // The rows that stay keep their order: drop the ids from the order
        // instead of sorting again. Only a list whose order is not in step with
        // its rows (a direct assignment with repeated ids) is sorted again.
        let orderIsCurrent = sortedIds.count == photos.count
        let order = PhotoCompressionListLogic.removing(ids, from: sortedIds)
        let remaining = photos.filter { !ids.contains($0.id) }
        listedCount = remaining.count
        editRows { $0 = remaining }
        refreshSelectedSize()
        if orderIsCurrent {
            sortedIds = order
            rowIndexById = PhotoCompressionListLogic.indexByFirstId(photos.map(\.id))
            cachedDisplayAssets = nil
        } else {
            rebuildDisplayOrder()
        }
        eligibleCount -= allPhotoAssets
            .filter { ids.contains($0.id) && PhotoCompressionPolicy.isCandidate($0, excluding: compressedCopyIds, showAll: true) }
            .count
        allPhotoAssets.removeAll { ids.contains($0.id) }
        updateFilterHidesPhotos()
    }

    private func updateFilterHidesPhotos() {
        filterHidesPhotos = !showAllPhotos && photos.count < eligibleCount
    }

    /// Rebuilds `photos` from the last fetch. Per-row quality picks and row
    /// states ("Already compressed", failure reasons) survive.
    private func applyFilter() {
        guard !isCompressing else { return }
        let previous = Dictionary(photos.map { ($0.id, $0) }, uniquingKeysWith: { first, _ in first })
        // Read once: `defaultPreset` builds the preset list (localized labels)
        // and reads the preferences, which is far too much work to repeat for
        // every one of 25,000 rows.
        let fallbackPreset = defaultPreset
        let items = PhotoCompressionPolicy.candidates(from: allPhotoAssets, excluding: compressedCopyIds, showAll: showAllPhotos)
            .map { asset in
                var item = PhotoItem(id: asset.id, asset: asset, selectedPreset: previous[asset.id]?.selectedPreset ?? fallbackPreset)
                if let state = previous[asset.id]?.compressionState { item.compressionState = state }
                return item
            }
        photos = items
        selectedIds.formIntersection(photos.map(\.id))
        updateFilterHidesPhotos()
    }

    func toggleSelection(_ id: String) {
        selectedIds.toggle(id)
    }

    var allSelected: Bool {
        listedCount > 0 && selectedIds.count == listedCount
    }

    func selectAll() {
        selectedIds = Set(photos.map(\.id))
    }

    func deselectAll() {
        selectedIds.removeAll()
    }

    /// The bottom-bar quality picker: one choice for every selected photo.
    func setPresetForSelected(_ preset: PhotoCompressionPreset) {
        let ids = selectedIds
        editRows { rows in
            for index in rows.indices where ids.contains(rows[index].id) {
                rows[index].selectedPreset = preset
            }
        }
    }

    /// The shared preset of the selection, or nil when it is mixed.
    var selectedPreset: PhotoCompressionPreset? {
        // One pass, no copy of the selected rows.
        var shared: PhotoCompressionPreset?
        for item in photos where selectedIds.contains(item.id) {
            guard let current = shared else {
                shared = item.selectedPreset
                continue
            }
            if item.selectedPreset.id != current.id { return nil }
        }
        return shared
    }

    func setPreset(_ preset: PhotoCompressionPreset, for photoId: String) {
        if let index = rowIndex(of: photoId) {
            editRows { $0[index].selectedPreset = preset }
        }
    }

    /// One choice for every selected photo: compress to at most `megabytes`.
    func setMaxSizeForSelected(megabytes: Double) {
        setPresetForSelected(.maxSize(megabytes: megabytes))
    }

    nonisolated static func sizeKey(_ id: String, _ preset: PhotoCompressionPreset) -> String { "\(id)|\(preset.id)" }

    /// The real size from "Check Sizes" for the row's current preset.
    func measuredSize(for photo: PhotoItem) -> Int64? {
        measuredSizes[Self.sizeKey(photo.id, photo.selectedPreset)]
    }

    /// True when a "Max size" preset leaves this photo as is: it is already
    /// at or under the limit, so no copy is made.
    nonisolated static func isAlreadyUnderTarget(_ asset: AssetSummary, preset: PhotoCompressionPreset) -> Bool {
        guard let target = preset.targetBytes else { return false }
        return asset.fileSize <= target
    }

    /// Encodes each selected photo without saving, so the user can review
    /// the real result sizes before Compress.
    func measureSelected() {
        guard !isMeasuring, !isCompressing else { return }
        let items = photos.filter { selectedIds.contains($0.id) && measuredSize(for: $0) == nil
            && !Self.isAlreadyUnderTarget($0.asset, preset: $0.selectedPreset) }
        guard !items.isEmpty else { return }
        isMeasuring = true
        measureTask = Task {
            defer {
                isMeasuring = false
                measureTask = nil
            }
            for item in items {
                if Task.isCancelled { return }
                let key = Self.sizeKey(item.id, item.selectedPreset)
                do {
                    measuredSizes[key] = try await compressionService.measureCompressedSize(assetId: item.id, preset: item.selectedPreset)
                } catch {
                    switch Self.measureFailure(for: error) {
                    case .cannotFit:
                        // Marks "can't reach" for the row: 0 never comes from a real encode.
                        measuredSizes[key] = 0
                    case .cancelled:
                        // The screen closed. Leaving is not a failure, so show nothing.
                        return
                    case .message(let text):
                        // A load or encode failure is not "can't fit". Say what failed.
                        errorMessage = text
                    }
                }
            }
        }
    }

    /// What a failed "Check Sizes" encode means for the row.
    enum MeasureFailure: Equatable {
        case cannotFit
        case cancelled
        case message(String)
    }

    nonisolated static func measureFailure(for error: Error) -> MeasureFailure {
        if error is CancellationError { return .cancelled }
        switch error as? PhotoCompressionError {
        case .cancelled?: return .cancelled
        case .cannotReachTarget?: return .cannotFit
        default: return .message(error.localizedDescription)
        }
    }

    /// Conservative synchronous savings estimate for the row hint: scale the
    /// original by quality and, when downscaling, by the area ratio.
    func estimateSize(for photo: PhotoItem) -> Int64 {
        if let target = photo.selectedPreset.targetBytes {
            return min(target, photo.asset.fileSize)
        }
        var factor = Double(photo.selectedPreset.quality)
        if let maxDim = photo.selectedPreset.maxDimension {
            let longest = Double(max(photo.asset.pixelWidth, photo.asset.pixelHeight))
            if longest > Double(maxDim) {
                let scale = Double(maxDim) / longest
                factor *= scale * scale
            }
        }
        return Int64(Double(photo.asset.fileSize) * min(factor, 1.0))
    }

    func deletePhoto(id: String) async -> Bool {
        guard !isDeleting, !isCompressing else { return !photos.contains(where: { $0.id == id }) }
        errorMessage = nil
        isDeleting = true
        defer { isDeleting = false }
        // Through the shared pipeline rather than a bare `deleteAssets`: this is
        // the same user-visible delete every other cleanup tool performs, so it
        // owes a ledger row (Activity + lifetime freed) and must reconcile a
        // partial failure instead of dropping `deletionOutcome` on the floor.
        let size = photos.first(where: { $0.id == id })?.asset.fileSize ?? 0
        let outcome = await CleanupDeletion.delete(
            requestedIds: [id],
            kind: .photoCompression,
            sizeById: [id: size],
            apply: { removed in
                removePhotos(removed)
                selectedIds.subtract(removed)
            }
        )
        errorMessage = outcome.errorMessage
        return !photos.contains(where: { $0.id == id })
    }

    /// Starts the batch on a VM-owned task so the screen can cancel it on
    /// disappear (COMP-08). Idempotent while a batch is running.
    func startBatchCompression(modelContext: ModelContext) {
        guard batchTask == nil else { return }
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
        measureTask?.cancel()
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
        removePhotos(done)
        selectedIds.subtract(done)
        isCompressing = false
        keptOriginals = outcome.kept
        var retryError = errorMessage
        let finished = editRows {
            outcome.updateRetryFeedback(in: &$0, state: \.compressionState, error: &retryError)
        }
        errorMessage = retryError
        if finished { success() }
    }

    /// "Keep Both" on the Originals Kept alert. `OriginalsCommit.commit`
    /// already journaled these rows as kept-both, so the library needs no
    /// change: close the decision and show the outcome on each row.
    func keepBoth() {
        let ids = Set(keptOriginals.map(\.assetId))
        keptOriginals = []
        editRows { rows in
            for index in rows.indices where ids.contains(rows[index].id) {
                rows[index].compressionState = .keptOriginal(reason: L10n.string("Original kept — both versions in your library"))
            }
        }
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
        removePhotos(completed)
        selectedIds.subtract(completed)
        editRows { outcome.updateRemainingRows(&$0, attempted: attempted, state: \.compressionState) }
        keptOriginals = outcome.kept
    }

    func compressSelected(modelContext: ModelContext) async {
        guard !selectedIds.isEmpty, !isCompressing, !isDeleting else { return }
        errorMessage = nil
        batchSummary = nil

        // Re-encoding needs scratch space for the temp file; keep parity with the
        // video tool's headroom check.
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
        // matching the on-screen list instead of nondeterministic Set iteration.
        // Owned by CompressionBatchRunner.run; the VM only builds the inputs.
        let fileSizes = photos.reduce(into: [String: Int64]()) { $0[$1.id] = $1.asset.fileSize }

        // O(1) row lookup for the batch: per-item delete is a no-op while
        // `isCompressing`, and `fetch` drops a result that lands during it, so
        // no structural mutation can reorder rows mid-batch
        // and these indices stay valid until the terminal removal below.
        let indexById = PhotoCompressionListLogic.indexByFirstId(photos.map(\.id))

        let handlers = CompressionBatchRunner.Handlers(
            setState: { [weak self] index, state in
                self?.setCompressionState(state, at: index)
            },
            setPhase: { [weak self] phase in
                self?.phase = phase
            }
        )

        let isSizeUnknown: @MainActor @Sendable (Error) -> Bool = { error in
            guard let compressionError = error as? PhotoCompressionError else { return false }
            if case .sizeUnknown = compressionError { return true }
            return false
        }

        let result = await CompressionBatchRunner.run(
            title: L10n.string("Compressing Photos"),
            selected: selectedIds,
            fileSizes: fileSizes,
            indexById: indexById,
            alreadyCompletedIds: previouslyCompletedIds,
            isCancelled: { [weak self] in self?.isCancelled ?? true },
            isSizeUnknown: isSizeUnknown,
            modelContext: modelContext,
            handlers: handlers,
            deleteOriginals: deleteOriginals,
            execute: { [weak self] id, index, report in
                guard let self else { throw CancellationError() }
                guard let item = self.item(id: id) else { throw PhotoCompressionError.assetNotFound }
                let preset = item.selectedPreset
                let originalSize = item.asset.fileSize
                // Max size mode: a photo already under the limit is left as
                // is. No journal row, no copy.
                if Self.isAlreadyUnderTarget(item.asset, preset: preset) {
                    self.setCompressionState(.keptOriginal(
                        reason: L10n.format("Already under %@", preset.targetBytes?.formattedFileSize ?? "")), at: index)
                    return .skipped
                }
                // D1: journal the swap before it starts (see VideoCompressionViewModel).
                // Throws when the pending row is not durable — that aborts this
                // item before any library write (no journal, no swap).
                let swap = try CompressionSwap(
                    mediaType: .photo,
                    assetId: id,
                    originalSize: originalSize,
                    exportPreset: preset.id,
                    deletesOriginal: self.deleteOriginals,
                    modelContext: modelContext
                )
                do {
                    let compressResult = try await self.compressionService.compressPhoto(
                        assetId: id,
                        preset: preset,
                        // D1: the library write is about to start — from here a crash
                        // could strand a copy whose id the journal never learned.
                        onSaveWillCommit: {
                            swap.markSaveAttempted()
                        },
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
                        // Neither is a failure: History must not render a red badge.
                        await swap.markSkipped()
                        throw error
                    }
                    if let compressionError = error as? PhotoCompressionError,
                       case .cannotReachTarget = compressionError {
                        // Max size mode could not fit: nothing was saved.
                        await swap.markSkipped()
                        self.setCompressionState(.keptOriginal(reason: compressionError.localizedDescription), at: index)
                        return .skipped
                    }
                    if let compressionError = error as? PhotoCompressionError,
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
        removePhotos(successfulIds)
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
