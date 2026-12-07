import SwiftUI

@Observable
@MainActor
final class LargeFilesViewModel {
    var assets: [AssetSummary] = [] {
        didSet { invalidateFilterCache() }
    }
    var isLoading = true
    private(set) var hasLoadedAssets = false
    var selectedIds: Set<String> = [] {
        didSet {
            refreshTotals()
            if hasLoadedAssets { SavedScanStore.saveSelection(selectedIds, name: Self.savedName) }
        }
    }
    /// Checked files survive a quit (Settings > Clear Saved Scans removes them).
    static let savedName = "largeFiles"
    var mediaFilter: MediaFilter = .all {
        didSet {
            if mediaFilter == .photos, sortOrder == .longest { sortOrder = .largest }
            invalidateFilterCache()
        }
    }
    var sortOrder: MediaSortOrder = .largest {
        didSet { invalidateFilterCache() }
    }
    var errorMessage: String?
    /// Set when a load/refresh had to drop picks that fell below the size
    /// slider, so the selection does not disappear without explanation. Kept
    /// separate from `errorMessage`, which is the failure channel and gates the
    /// success celebration.
    ///
    /// Carries an identity, not just text: two identical losses in a row would
    /// otherwise produce an equal value, and the view's `onChange` would only
    /// fire for the first.
    struct DroppedSelectionNotice: Equatable {
        let id = UUID()
        let text: String
    }
    private(set) var droppedSelectionNotice: DroppedSelectionNotice?
    var isDeleting = false

    // Share/export state
    var isPreparingShare = false
    var shareProgress: (completed: Int, total: Int) = (0, 0)
    var sharePayload: SharePayload?
    /// Temp folder backing the current share payload (or the just-finished
    /// export), tracked independently of `urls` so cleanup can always find it
    /// (LF-09).
    private(set) var shareExportFolder: URL?
    private var shareTask: Task<Void, Never>?
    /// The shortfall warning the last export set, so a later complete export can clear it.
    private(set) var lastShareShortfall: String?
    private var shareGeneration: UUID?
    typealias ShareExporter = @MainActor ([String], @escaping @MainActor @Sendable (Int, Int) -> Void) async -> (folder: URL, urls: [URL])
    private let shareExporter: ShareExporter

    init(shareExporter: @escaping ShareExporter = { ids, progress in
        await PhotoLibraryService.shared.exportAssetsForSharing(identifiers: ids, onProgress: progress)
    }) {
        self.shareExporter = shareExporter
    }
    /// Names of export folders a presented share sheet still reads. Static
    /// because the orphan sweep is static and must see every instance's folders.
    private static var liveShareExportFolderNames = Set<String>()
    /// The sweep must not remove folders belonging to an export in progress.
    private static var activeShareExports = 0

    /// Live view of the persisted preference (LF-06): never diverges from what
    /// Settings wrote, and any write goes straight to `AppPreferences`.
    var thresholdMB: Double {
        get { AppPreferences.largeFileThresholdMB() }
        set { AppPreferences.saveLargeFileThresholdMB(newValue) }
    }

    private let photoService = PhotoLibraryService.shared

    var thresholdBytes: Int64 {
        // Delegate to the shared helper so this stays in lockstep with any other
        // call site (e.g. the Storage dashboard's "Large Files" reclaim win).
        AppPreferences.largeFileThresholdBytes()
    }

    /// "Min size" label for the threshold slider. Uses the SAME byte formatter
    /// as the list rows (LF-05), so the stated minimum can never disagree with
    /// how a threshold-sized file renders in the list (a decimal "10 MB" label
    /// next to a binary "9.5 MB" row was the pre-fix inconsistency).
    ///
    /// `%@` rather than string interpolation: the size is already formatted for
    /// the locale, and the surrounding words need translating, so the two are
    /// joined by the catalog instead of by Swift.
    static func minSizeLabel(thresholdMB: Double) -> String {
        L10n.format("Min size: %@", Int64(thresholdMB * 1_000_000).formattedFileSize)
    }

    /// Text for the notice shown when a load or refresh drops picks that fell
    /// below the slider. Static and pure so the count and the limit are testable
    /// without a photo library, and so the limit renders through the same byte
    /// formatter as every other size in this feature: `thresholdMB` is a Double
    /// in megabytes, so passing it straight to the byte formatter rendered a
    /// 10 MB limit as "10 bytes".
    static func droppedSelectionNoticeText(count: Int, thresholdMB: Double, language: AppLanguage? = nil) -> String {
        L10n.format(
            "%lld pick cleared: below the %@ size limit.",
            language: language,
            fallback: "%lld picks cleared: below the %@ size limit.",
            count,
            Formatters.fileSize(Int64(thresholdMB * 1_000_000), language: language)
        )
    }

    // MARK: - Filtering cache (LF-07)

    private var cachedFiltered: [AssetSummary]?
    private var cachedThreshold: Int64?
    private var cacheDirty = true

    /// Assets whose `fileSize` came back 0 (unknown) and are therefore excluded
    /// from the list; surfaced in the UI so big files don't vanish silently (LF-10).
    /// Derived directly from `assets` (not from the filtered-cache) so it can
    /// never go stale between cache invalidations.
    var zeroSizeCount: Int {
        assets.lazy.filter { $0.fileSize == 0 }.count
    }

    var filteredAssets: [AssetSummary] {
        let threshold = thresholdBytes
        if cacheDirty || cachedFiltered == nil || cachedThreshold != threshold {
            rebuildFiltered(threshold: threshold)
        }
        return cachedFiltered ?? []
    }

    private func rebuildFiltered(threshold: Int64) {
        let result = MediaAssetFilter.apply(
            from: assets.filter { $0.fileSize >= threshold },
            mediaFilter: mediaFilter,
            sortOrder: sortOrder
        )
        cachedFiltered = result
        cachedThreshold = threshold
        cacheDirty = false
        refreshTotals(from: result)
    }

    /// Memoized totals (C13): `totalSize`/`selectedSize`/`selectedVisibleCount`
    /// each reduced the filtered array on every render. Refreshed eagerly —
    /// from `rebuildFiltered()` and from the `selectedIds` didSet — so the
    /// cached values can never go stale between filter invalidations.
    private(set) var cachedTotalSize: Int64 = 0
    private(set) var cachedSelectedSize: Int64 = 0
    private(set) var cachedSelectedVisibleCount = 0

    private func refreshTotals() {
        refreshTotals(from: filteredAssets)
    }

    private func refreshTotals(from visible: [AssetSummary]) {
        cachedTotalSize = visible.reduce(0) { $0 + $1.fileSize }
        cachedSelectedSize = visible.totalFileSize(selectedIds: selectedIds)
        cachedSelectedVisibleCount = visible.reduce(0) { $0 + (selectedIds.contains($1.id) ? 1 : 0) }
    }

    private func invalidateFilterCache() {
        cacheDirty = true
        // Eager rebuild: assets/filter/sort mutations are infrequent (load,
        // delete, control changes), and this keeps the cached totals exact on
        // the very next render instead of one pass behind.
        refreshTotals()
    }

    var totalSize: Int64 {
        cachedTotalSize
    }

    var selectedSize: Int64 {
        cachedSelectedSize
    }

    var selectedVisibleCount: Int {
        cachedSelectedVisibleCount
    }

    var areAllVisibleSelected: Bool {
        !filteredAssets.isEmpty && selectedVisibleCount == filteredAssets.count
    }

    /// Currently-selected ids that are still visible under the active filters.
    var visibleSelectedIds: [String] {
        Array(Set(filteredAssets.map(\.id)).intersection(selectedIds))
    }

    func loadIfNeeded() async {
        guard !hasLoadedAssets else { return }
        await load()
    }

    func load(
        fetchAssets: @MainActor () async -> [AssetSummary] = { await PhotoLibraryService.shared.fetchAssets(filter: .allMedia) },
        readSelection: @MainActor (String) async -> Set<String> = SavedScanStore.selection(name:)
    ) async {
        isLoading = true
        defer { isLoading = false }
        errorMessage = nil
        let firstLoad = !hasLoadedAssets
        let allAssets = await fetchAssets()
        guard !Task.isCancelled, !firstLoad || !hasLoadedAssets else { return }
        let savedPicks = firstLoad ? await readSelection(Self.savedName) : nil
        // Both the assets and the picks belong to this load. A newer first
        // load may already have presented a different library snapshot.
        guard !Task.isCancelled, !firstLoad || !hasLoadedAssets else { return }
        apply(allAssets, restoring: savedPicks)
    }

    /// Re-fetch without flipping `isLoading`, so existing content stays under the pull-to-refresh
    /// spinner. Current `mediaFilter`/`sortOrder`/`thresholdMB` state is preserved.
    func refresh() async {
        errorMessage = nil
        let allAssets = await photoService.fetchAssets(filter: .allMedia)
        apply(allAssets)
    }

    /// Shared load/refresh pipeline (de-slop D3).
    private func apply(_ newAssets: [AssetSummary], restoring savedPicks: Set<String>? = nil) {
        assets = newAssets.sorted { $0.fileSize > $1.fileSize }
        // Drop picks for files that no longer exist AND for files this list can
        // never show (below the size threshold, including zero-size unknowns):
        // an undisplayable pick would hold the action bar open with nothing
        // visible to act on. Picks hidden only by the media filter or the sort
        // order are kept.
        //
        // This runs on every load and refresh, so raising the slider and then
        // refreshing clears the now-below-threshold picks. That is deliberate —
        // the notice below tells the user instead of dropping them silently.
        let threshold = thresholdBytes
        let displayableIds = Set(newAssets.lazy.filter { $0.fileSize >= threshold }.map(\.id))
        let existingIds = Set(newAssets.lazy.map(\.id))
        // Only below-threshold picks need explaining; a pick whose file is gone
        // from the library is self-evident.
        // Saved picks come back first; the rules below then drop the ones that
        // no longer apply.
        if let savedPicks { selectedIds = savedPicks }
        let clearedBelowThreshold = selectedIds.intersection(existingIds).subtracting(displayableIds).count
        selectedIds.formIntersection(displayableIds)
        droppedSelectionNotice = clearedBelowThreshold == 0
            ? nil
            : DroppedSelectionNotice(
                text: Self.droppedSelectionNoticeText(
                    count: clearedBelowThreshold,
                    thresholdMB: thresholdMB
                )
            )
        hasLoadedAssets = true
        // Keep the saved picks in step with the ones that survived.
        if savedPicks != nil { SavedScanStore.saveSelection(selectedIds, name: Self.savedName) }
    }

    func toggleSelection(_ id: String) {
        selectedIds.toggle(id)
    }

    /// Select All / Deselect All act on the visible files. Picks hidden by the
    /// media filter or the sort order are kept, so peeking at another filter
    /// never throws away a selection. Picks that fall below the size slider are
    /// dropped on the next load/refresh — see `apply`, which surfaces the loss
    /// via `droppedSelectionNotice`.
    func selectAll() {
        selectedIds.formUnion(filteredAssets.map(\.id))
    }

    func deselectAll() {
        selectedIds.subtract(filteredAssets.map(\.id))
    }

    /// Returns how many files PhotoKit really deleted (0 on a decline, a
    /// failure, or ids that were already gone).
    @discardableResult
    func deleteSelected() async -> Int {
        let visibleSelectedIds = Set(filteredAssets.map(\.id)).intersection(selectedIds)
        guard !visibleSelectedIds.isEmpty, !isDeleting else { return 0 }
        errorMessage = nil
        isDeleting = true
        defer { isDeleting = false }
        // Freed bytes must be attributed from the pre-delete metadata — these
        // are the largest files in the library, so under-reporting here would
        // visibly understate the savings screen.
        let sizeById = assets.reduce(into: [String: Int64]()) { $0[$1.id] = $1.fileSize }
        let outcome = await CleanupDeletion.delete(
            requestedIds: visibleSelectedIds,
            kind: .largeFiles,
            sizeById: sizeById,
            apply: { deletedIds in
                assets.removeAll { deletedIds.contains($0.id) }
                selectedIds.subtract(deletedIds)
            }
        )
        errorMessage = outcome.errorMessage
        return outcome.deleted.count
    }

    /// Deletes a single asset (used by the per-row trash button and the
    /// in-preview Delete action). Leaves selection mode untouched.
    func deleteAsset(id: String) async -> Bool {
        guard !isDeleting else { return !assets.contains(where: { $0.id == id }) }
        errorMessage = nil
        isDeleting = true
        defer { isDeleting = false }
        let sizeById = assets.reduce(into: [String: Int64]()) { $0[$1.id] = $1.fileSize }
        let outcome = await CleanupDeletion.delete(
            requestedIds: [id],
            kind: .largeFiles,
            sizeById: sizeById,
            apply: {
                // Reconcile exactly what was deleted before surfacing the error.
                guard $0.contains(id) else { return }
                assets.removeAll { $0.id == id }
                selectedIds.remove(id)
            }
        )
        errorMessage = outcome.errorMessage
        return !assets.contains(where: { $0.id == id })
    }

    // MARK: - Share / Export

    /// Exports the visible selected assets to temp files and, when ready,
    /// publishes a `SharePayload` that the view presents in a share sheet.
    func startShare() {
        let ids = visibleSelectedIds
        guard !ids.isEmpty, !isPreparingShare else { return }
        isPreparingShare = true
        let generation = UUID()
        shareGeneration = generation
        shareProgress = (0, ids.count)
        // D10 (LF-09 residual): sweep leftovers from previous sessions FIRST —
        // e.g. an export that finished after the user navigated back, whose
        // payload was set on a VM whose sheet never appeared. The sweep skips
        // folders a share sheet still holds, and waits while any export runs.
        if Self.activeShareExports == 0 {
            Self.removeOrphanedShareExportFolders(keeping: Self.liveShareExportFolderNames)
        }
        Self.activeShareExports += 1
        // Strong capture (LF-09): the VM stays alive for the whole export so the
        // cleanup below always runs, even if the owning view is torn down while
        // the export is in flight.
        shareTask = Task {
            let export = await self.shareExporter(ids) { [weak model = self] completed, total in
                guard model?.shareGeneration == generation else { return }
                model?.shareProgress = (completed, total)
            }
            Self.activeShareExports -= 1
            let (folder, urls) = export
            guard self.shareGeneration == generation, !Task.isCancelled else {
                Self.removeExportFolder(at: folder)
                return
            }
            self.shareGeneration = nil
            self.shareTask = nil
            self.shareExportFolder = folder
            if urls.isEmpty {
                Self.removeExportFolder(at: folder)
                self.shareExportFolder = nil
                self.errorMessage = L10n.string("Couldn't prepare the selected items to share.")
            } else {
                // Folder stays on disk until the share sheet is dismissed, and
                // is protected from the sweep until then.
                Self.liveShareExportFolderNames.insert(folder.lastPathComponent)
                self.sharePayload = SharePayload(urls: urls)
                // Some items did not export: say how many, rather than sharing a
                // shorter set without a word.
                let shortfall = Self.shareShortfallMessage(requested: ids.count, returned: urls.count)
                if let shortfall {
                    self.errorMessage = shortfall
                } else if let previous = self.lastShareShortfall, self.errorMessage == previous {
                    // A complete export clears the warning from an earlier one. Any
                    // other error stays, because it is not this export's message.
                    self.errorMessage = nil
                }
                self.lastShareShortfall = shortfall
            }
            self.isPreparingShare = false
        }
    }

    /// The message for an export that returned fewer files than requested (an
    /// item that is gone, or whose copy failed to write), or nil when all came
    /// back. Pure, so the count rule is tested directly.
    static func shareShortfallMessage(requested: Int, returned: Int) -> String? {
        let failed = requested - returned
        guard failed > 0 else { return nil }
        return L10n.format("%lld of %lld items couldn't be prepared to share.", failed, requested)
    }

    func cancelShare() {
        shareGeneration = nil
        shareTask?.cancel()
        shareTask = nil
        isPreparingShare = false
    }

    /// Removes the temp export folder once the share sheet is dismissed.
    func cleanupShareExport() {
        if let folder = shareExportFolder {
            Self.removeExportFolder(at: folder)
            Self.liveShareExportFolderNames.remove(folder.lastPathComponent)
        }
        shareExportFolder = nil
        sharePayload = nil
    }

    /// Idempotent: removing a folder that no longer exists is a no-op (LF-09).
    static func removeExportFolder(at folder: URL) {
        try? FileManager.default.removeItem(at: folder)
    }

    /// Removes folders left by previous exports, except those in active sheets.
    static func removeOrphanedShareExportFolders(
        in directory: URL = FileManager.default.temporaryDirectory,
        keeping live: Set<String> = []
    ) {
        guard let contents = try? FileManager.default.contentsOfDirectory(at: directory, includingPropertiesForKeys: nil) else {
            return
        }
        for url in contents where url.lastPathComponent.hasPrefix(PhotoLibraryService.shareExportFolderPrefix) && !live.contains(url.lastPathComponent) {
            try? FileManager.default.removeItem(at: url)
        }
    }
}
